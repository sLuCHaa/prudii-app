package com.prudii.mail.data

import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.openTestDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore
    private lateinit var repo: MailRepository

    @Before fun setUp() { db = openTestDb("repo.db"); store = MailStore(db); repo = MailRepository(db) }
    @After fun tearDown() { db.close() }

    @Test fun readOverlayWins() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val id = store.putPage(folder, listOf(newMail(1))).single()
        assertEquals(1, repo.folders().first().single().unread)
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        assertTrue(repo.mails(MailScope.Folder(folder.id), MailFilter.ALL).all().single().read)
        assertEquals(0, repo.folders().first().single().unread)
        store.reconcile(folder.id, 1, 1, mapOf(1L to MailFlags(false, false)))
        assertTrue(repo.mails(MailScope.Folder(folder.id), MailFilter.ALL).all().single().read)
        assertTrue(repo.mail(id).first()!!.row.read)
        assertEquals(0, repo.mails(MailScope.Folder(folder.id), MailFilter.UNREAD).all().size)
    }

    @Test fun aFolderIsCompleteOnceAllMailsOfTheServerAreHere() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        suspend fun complete() = repo.folders().first().single().complete
        assertFalse("not known", complete())
        store.putPage(folder.copy(serverMessages = 2), listOf(newMail(1)))
        assertFalse(complete())
        store.putPage(folder.copy(serverMessages = 2), listOf(newMail(2)))
        assertTrue(complete())
        store.startReload(folder.id, 2)
        store.putPage(folder.copy(serverMessages = 2), listOf(newMail(11, messageId = "x")))
        assertFalse("rows that wait for a match do not count", complete())
        store.putFolders("a", emptyList())
        store.putPage(store.folder(db, "a").copy(serverMessages = 0), emptyList())
        assertTrue("empty", complete())
    }

    @Test fun moveHidesTheMail() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val ids = store.putPage(folder, listOf(newMail(1, at = 10), newMail(2, at = 20), newMail(3, at = 30)))
        val scope = MailScope.Folder(folder.id)
        val order = repo.mails(scope, MailFilter.ALL).all().map { it.id }
        for ((type, state) in listOf(OpType.MOVE to OpState.WAITING, OpType.DELETE to OpState.WAITING, OpType.MOVE to OpState.FAILED)) {
            val opId = db.accountDao().insertOp(op("a", ids[1], type, state = state))
            assertEquals(order - ids[1], repo.mails(scope, MailFilter.ALL).all().map { it.id })
            assertEquals(0, repo.mail(ids[1]).first()?.let { 1 } ?: 0)
            db.pendingOpDao().delete(opId)
            val back = repo.mails(scope, MailFilter.ALL).all().map { it.id }
            assertEquals(order, back)
            assertEquals(order.indexOf(ids[1]), back.indexOf(ids[1]))
        }
    }

    @Test fun aFailedActionTellsWhatWasPlannedAndWhatHoldsWithoutIt() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a")
        val archive = store.folder(db, "a", "Old", FolderRole.ARCHIVE)
        val (moved, read, gone) = store.putPage(inbox, (1L..3L).map { newMail(it) })
        suspend fun failed(op: PendingOpEntity) = db.accountDao().insertOp(op.copy(state = OpState.FAILED, reason = OpReason.REFUSED))
        failed(op("a", moved, OpType.MOVE).copy(targetFolderId = archive.id))
        failed(op("a", read, OpType.READ, true))
        failed(op("a", gone, OpType.STAR, true))
        db.mailDao().delete(gone)
        val (move, mark, star) = repo.failedOps().first()
        assertEquals("a" to "subject 1", move.accountId to move.subject)
        assertEquals(FolderRole.INBOX to "INBOX", move.sourceRole to move.sourceName)
        assertEquals(FolderRole.ARCHIVE to "Old", move.targetRole to move.targetName)
        assertEquals(true to false, mark.value to mark.serverValue)
        assertEquals(null to null, mark.targetRole to mark.targetName)
        assertEquals(listOf(null, null, ""), listOf(star.sourceRole, star.serverValue, star.subject))
        assertEquals(listOf(true, false), listOf(move, star).map { it.mailExists })
        // Until it is discarded, a failed move still hides its mail.
        assertEquals(listOf(read), repo.mails(MailScope.Folder(inbox.id), MailFilter.ALL).all().map { it.id })
        db.pendingOpDao().delete(move.id)
        assertEquals(setOf(moved, read), repo.mails(MailScope.Folder(inbox.id), MailFilter.ALL).all().map { it.id }.toSet())
    }

    @Test fun rowsOfManyMails() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a")
        val (kept, hidden, starred) = store.putPage(inbox, (1L..3L).map { newMail(it) })
        db.accountDao().insertOp(op("a", hidden, OpType.MOVE))
        db.accountDao().insertOp(op("a", starred, OpType.STAR, true))
        val rows = repo.rows((1L..40_000L).toSet()).first().associateBy { it.id }
        assertEquals(setOf(kept, starred), rows.keys)
        assertEquals(true, rows.getValue(starred).starred)
        assertEquals(FolderRole.INBOX, rows.getValue(kept).folder)
        assertEquals(emptyList<MailRow>(), repo.rows(emptySet()).first())
    }

    @Test fun gmailCopyShowsOnce() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val all = store.folder(db, "a", "ALL", FolderRole.ALL)
        store.putPage(inbox, listOf(newMail(1, gmailId = "g1", starred = true), newMail(2, gmailId = "g2")))
        store.putPage(all, listOf(newMail(7, gmailId = "g1", starred = true), newMail(8, gmailId = "g2"), newMail(9, gmailId = null)))
        assertEquals(1, repo.mails(MailScope.Starred(null), MailFilter.ALL).all().size)
        assertEquals(1, repo.mails(MailScope.Starred("a"), MailFilter.ALL).all().size)
        assertEquals(3, repo.mails(MailScope.AllOf(FolderRole.ALL), MailFilter.ALL).all().size)
        assertEquals(2, repo.mails(MailScope.AllOf(FolderRole.INBOX), MailFilter.ALL).all().size)
    }

    @Test fun listUsesTheIndex() {
        val sql = com.prudii.mail.data.db.FOLDER_LIST_SQL.replace(Regex(":\\w+"), "0")
        val plan = StringBuilder()
        db.openHelper.writableDatabase.query("EXPLAIN QUERY PLAN $sql").use { c ->
            while (c.moveToNext()) plan.append(c.getString(c.getColumnIndexOrThrow("detail"))).append('\n')
        }
        assertTrue(plan.toString(), plan.contains("index_mails_folderId_receivedAt"))
    }
}
