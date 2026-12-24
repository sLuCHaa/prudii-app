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

    @Test fun neighbour_crosses_accounts_in_all_inboxes() = runBlocking {
        db.account("a"); db.account("b")
        val ia = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val ib = store.folder(db, "b", "INBOX", FolderRole.INBOX)
        val (a1, a3) = store.putPage(ia, listOf(newMail(1, at = 100), newMail(3, at = 300)))
        val (b2) = store.putPage(ib, listOf(newMail(2, at = 200)))
        val all = MailScope.AllOf(FolderRole.INBOX)
        assertEquals(b2, repo.neighbour(a3, true, all, MailFilter.ALL))
        assertEquals(a1, repo.neighbour(b2, true, all, MailFilter.ALL))
        assertEquals(null, repo.neighbour(a1, true, all, MailFilter.ALL))
        assertEquals(b2, repo.neighbour(a1, false, all, MailFilter.ALL))
        assertEquals(null, repo.neighbour(a3, false, all, MailFilter.ALL))
        // In one folder the other account does not count.
        assertEquals(a1, repo.neighbour(a3, true, MailScope.Folder(ia.id), MailFilter.ALL))
    }

    @Test fun sort_by_subject_ignores_prefix() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val subjects = listOf("Cherry", "AW: Banana", "re: Date", "Fwd: RE: wg: Apple", "Note: Elder")
        val ids = store.putPage(inbox, subjects.mapIndexed { i, s -> newMail(i + 1L, subject = s) })
        val byName = ids.zip(subjects).toMap()
        val scope = MailScope.Folder(inbox.id)
        val asc = repo.mails(scope, MailFilter.ALL, sort = MailSort.SUBJECT_ASC).all().map { byName.getValue(it.id) }
        assertEquals(listOf("Fwd: RE: wg: Apple", "AW: Banana", "Cherry", "re: Date", "Note: Elder"), asc)
        val desc = repo.mails(MailScope.AllOf(FolderRole.INBOX), MailFilter.ALL, sort = MailSort.SUBJECT_DESC).all().map { byName.getValue(it.id) }
        assertEquals(asc.reversed(), desc)
        val senders = store.putPage(store.folder(db, "a", "Other", FolderRole.CUSTOM), listOf(newMail(11, fromName = "Zed"), newMail(12, fromName = "amy")))
        val bySender = repo.mails(MailScope.Folder(db.folderDao().folders("a").first { it.role == FolderRole.CUSTOM }.id), MailFilter.ALL, sort = MailSort.SENDER_ASC).all().map { it.id }
        assertEquals(listOf(senders[1], senders[0]), bySender)
    }

    @Test fun neighbour_follows_sort() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        // Newest first would be c, b, a; by subject it is a, b, c with the dates the other way round.
        val (c, b, a) = store.putPage(inbox, listOf(newMail(1, at = 300, subject = "Cc"), newMail(2, at = 200, subject = "Re: Bb"), newMail(3, at = 100, subject = "Aa")))
        val scope = MailScope.Folder(inbox.id)
        val all = MailScope.AllOf(FolderRole.INBOX)
        for (s in listOf(scope, all)) {
            assertEquals(b, repo.neighbour(a, true, s, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
            assertEquals(c, repo.neighbour(b, true, s, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
            assertEquals(null, repo.neighbour(c, true, s, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
            assertEquals(b, repo.neighbour(c, false, s, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
            assertEquals(null, repo.neighbour(a, false, s, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
            assertEquals(b, repo.neighbour(c, true, s, MailFilter.ALL, sort = MailSort.SUBJECT_DESC))
            assertEquals(b, repo.neighbour(a, true, s, MailFilter.ALL, sort = MailSort.DATE_ASC))
            assertEquals(c, repo.neighbour(b, true, s, MailFilter.ALL, sort = MailSort.DATE_ASC))
            assertEquals(a, repo.neighbour(b, true, s, MailFilter.ALL, sort = MailSort.DATE_DESC))
        }
        // A mail waiting to move is not a neighbour.
        db.accountDao().insertOp(op("a", b, OpType.MOVE))
        assertEquals(c, repo.neighbour(a, true, scope, MailFilter.ALL, sort = MailSort.SUBJECT_ASC))
    }

    @Test fun counts_per_folder() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val trash = store.folder(db, "a", "Trash", FolderRole.TRASH)
        store.putPage(inbox, listOf(newMail(1, starred = true, read = true), newMail(2)))
        store.putPage(trash, listOf(newMail(3, starred = true), newMail(4, read = true)))
        val rows = repo.folders().first().associateBy { it.role }
        assertEquals(listOf(2, 1, 1), listOf(rows.getValue(FolderRole.INBOX).total, rows.getValue(FolderRole.INBOX).starred, rows.getValue(FolderRole.INBOX).unread))
        assertEquals(listOf(2, 0, 1), listOf(rows.getValue(FolderRole.TRASH).total, rows.getValue(FolderRole.TRASH).starred, rows.getValue(FolderRole.TRASH).unread))
    }

    @Test fun neighbour_respects_filter() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val ids = store.putPage(inbox, listOf(newMail(1, at = 100, read = false), newMail(2, at = 200, read = true), newMail(3, at = 300, read = false)))
        val all = MailScope.AllOf(FolderRole.INBOX)
        assertEquals(ids[1], repo.neighbour(ids[2], true, all, MailFilter.ALL))
        assertEquals(ids[0], repo.neighbour(ids[2], true, all, MailFilter.UNREAD))
        assertEquals(ids[2], repo.neighbour(ids[0], false, all, MailFilter.UNREAD))
        assertEquals(ids[0], repo.neighbour(ids[2], true, MailScope.Folder(inbox.id), MailFilter.UNREAD))
        // A mail waiting to move is not a neighbour.
        db.accountDao().insertOp(op("a", ids[1], OpType.MOVE))
        assertEquals(ids[0], repo.neighbour(ids[2], true, all, MailFilter.ALL))
    }

    @Test fun gmail_copy_counts_once_in_all_inboxes() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val other = store.folder(db, "a", "Label", FolderRole.INBOX)
        val (g1) = store.putPage(inbox, listOf(newMail(1, at = 100, gmailId = "g1")))
        store.putPage(other, listOf(newMail(2, at = 100, gmailId = "g1")))
        val (g3) = store.putPage(inbox, listOf(newMail(3, at = 200, gmailId = "g3")))
        val all = MailScope.AllOf(FolderRole.INBOX)
        assertEquals(2, repo.mails(all, MailFilter.ALL).all().size)
        assertEquals(g1, repo.neighbour(g3, true, all, MailFilter.ALL))
        assertEquals(null, repo.neighbour(g1, true, all, MailFilter.ALL))
        assertEquals(g3, repo.neighbour(g1, false, all, MailFilter.ALL))
    }

    @Test fun starred_hidden_in_inbox_only() = runBlocking {
        db.account("a"); db.account("b")
        val ia = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val ib = store.folder(db, "b", "INBOX", FolderRole.INBOX)
        val archive = store.folder(db, "a", "Archive", FolderRole.ARCHIVE)
        val (plain, marked) = store.putPage(ia, listOf(newMail(1, at = 100), newMail(2, at = 200, starred = true)))
        val (otherMarked) = store.putPage(ib, listOf(newMail(3, at = 300, starred = true)))
        val (archived) = store.putPage(archive, listOf(newMail(4, at = 400, starred = true)))
        val all = MailScope.AllOf(FolderRole.INBOX)
        suspend fun ids(scope: MailScope, hide: Boolean) = repo.mails(scope, MailFilter.ALL, hide).all().map { it.id }.toSet()
        assertEquals(setOf(plain, marked, otherMarked), ids(all, false))
        assertEquals(setOf(plain), ids(all, true))
        assertEquals(setOf(plain), ids(MailScope.Folder(ia.id), true))
        assertEquals(emptySet<Long>(), ids(MailScope.Folder(ib.id), true))
        assertEquals("other folders are not touched", setOf(archived), ids(MailScope.Folder(archive.id), true))
        // A star that waits to be sent counts at once, in both directions.
        db.accountDao().insertOp(op("a", plain, OpType.STAR, true))
        db.accountDao().insertOp(op("a", marked, OpType.STAR, false))
        assertEquals(setOf(marked), ids(all, true))
    }

    @Test fun starred_filter_still_shows_them() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val (_, marked) = store.putPage(inbox, listOf(newMail(1, at = 100), newMail(2, at = 200, starred = true)))
        assertEquals(listOf(marked), repo.mails(MailScope.AllOf(FolderRole.INBOX), MailFilter.STARRED, true).all().map { it.id })
        assertEquals(listOf(marked), repo.mails(MailScope.Folder(inbox.id), MailFilter.STARRED, true).all().map { it.id })
        assertEquals(listOf(marked), repo.mails(MailScope.Starred(null), MailFilter.ALL, true).all().map { it.id })
    }

    @Test fun unread_count_skips_hidden() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val archive = store.folder(db, "a", "Archive", FolderRole.ARCHIVE)
        val (_, marked) = store.putPage(inbox, listOf(newMail(1, at = 100, read = false), newMail(2, at = 200, read = false, starred = true)))
        store.putPage(archive, listOf(newMail(3, at = 300, read = false, starred = true)))
        fun unread(hide: Boolean) = runBlocking { repo.folders(hide).first().associate { it.role to it.unread } }
        assertEquals(mapOf(FolderRole.INBOX to 2, FolderRole.ARCHIVE to 1), unread(false))
        assertEquals(mapOf(FolderRole.INBOX to 1, FolderRole.ARCHIVE to 1), unread(true))
        db.accountDao().insertOp(op("a", marked, OpType.STAR, false))
        assertEquals(2, unread(true)[FolderRole.INBOX])
    }

    @Test fun neighbour_works_when_open_mail_is_hidden() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a", "INBOX", FolderRole.INBOX)
        val (older, open, newer) = store.putPage(inbox, listOf(newMail(1, at = 100), newMail(2, at = 200, starred = true), newMail(3, at = 300)))
        val all = MailScope.AllOf(FolderRole.INBOX)
        for (scope in listOf(all, MailScope.Folder(inbox.id))) {
            assertEquals(older, repo.neighbour(open, true, scope, MailFilter.ALL, true))
            assertEquals(newer, repo.neighbour(open, false, scope, MailFilter.ALL, true))
            // A hidden neighbour is skipped.
            assertEquals(older, repo.neighbour(newer, true, scope, MailFilter.ALL, true))
            assertEquals(open, repo.neighbour(newer, true, scope, MailFilter.ALL, false))
        }
    }

    @Test fun roleListUsesTheIndex() {
        val sql = com.prudii.mail.data.db.ROLE_LIST_SQL.replace(Regex(":\\w+"), "0")
        val plan = StringBuilder()
        db.openHelper.writableDatabase.query("EXPLAIN QUERY PLAN $sql").use { c ->
            while (c.moveToNext()) plan.append(c.getString(c.getColumnIndexOrThrow("detail"))).append('\n')
        }
        assertTrue(plan.toString(), plan.contains("index_mails_receivedAt_id"))
    }
}
