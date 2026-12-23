package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailActionsTest {
    private lateinit var db: AppDatabase
    private var now = 1_000L
    private val sent = mutableListOf<Pair<String, Long>>()
    private lateinit var queue: MailActions

    @Before fun setUp() { db = openOpDb(); queue = MailActions(db, { now }) { a, d -> sent += a to d } }

    @After fun tearDown() { db.close() }

    @Test fun noArchiveFolder() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val mail = db.mail("a", inbox, "1")
        assertEquals(QueueResult.NoFolder(FolderRole.ARCHIVE), queue.archive(setOf(mail)))
        assertEquals(0, db.accountDao().opCount("a"))
        assertTrue(sent.isEmpty())
    }

    @Test fun mixedSelectionQueuesNothingIfOneAccountLacksFolder() = runBlocking {
        db.account("a")
        db.account("b")
        val ia = db.folder("a", "INBOX", FolderRole.INBOX)
        db.folder("a", "Archive", FolderRole.ARCHIVE)
        val ib = db.folder("b", "INBOX", FolderRole.INBOX)
        val result = queue.archive(setOf(db.mail("a", ia, "1"), db.mail("b", ib, "1")))
        assertEquals(QueueResult.NoFolder(FolderRole.ARCHIVE), result)
        assertEquals(0, db.accountDao().opCount("a") + db.accountDao().opCount("b"))
    }

    @Test fun gmailArchivesToAllMail() = runBlocking {
        db.account("g", AccountKind.GMAIL)
        val inbox = db.folder("g", "INBOX", FolderRole.INBOX)
        val all = db.folder("g", "All", FolderRole.ALL)
        val mail = db.mail("g", inbox, "1")
        assertTrue(queue.archive(setOf(mail)) is QueueResult.Queued)
        assertEquals(all, db.pendingOpDao().forMail(mail).single().targetFolderId)
        assertEquals(listOf("g" to UNDO_MILLIS), sent)
    }

    @Test fun tellsWhereTheMailsGo() = runBlocking {
        db.account("g", AccountKind.GMAIL)
        val inbox = db.folder("g", "INBOX", FolderRole.INBOX)
        db.folder("g", "All", FolderRole.ALL)
        db.folder("g", "Trash", FolderRole.TRASH)
        assertEquals(setOf(FolderRole.ALL), (queue.archive(setOf(db.mail("g", inbox, "1"))) as QueueResult.Queued).targets)
        assertEquals(setOf(FolderRole.TRASH), (queue.trash(setOf(db.mail("g", inbox, "2"))) as QueueResult.Queued).targets)
    }

    /** SQLite takes a limited number of values in one query. */
    @Test fun aHugeSelection() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        db.folder("a", "Archive", FolderRole.ARCHIVE)
        val mail = db.mail("a", inbox, "1")
        val many = (1L..40_000L).toSet() + mail
        assertEquals(1, (queue.markRead(many, true) as QueueResult.Queued).opIds.size)
        assertEquals(1, (queue.archive(many) as QueueResult.Queued).opIds.size)
        assertEquals(0, (queue.deleteForever(many) as QueueResult.Queued).opIds.size)
    }

    @Test fun trashAndNoTrash() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val mail = db.mail("a", inbox, "1")
        assertEquals(QueueResult.NoFolder(FolderRole.TRASH), queue.trash(setOf(mail)))
        val trash = db.folder("a", "Trash", FolderRole.TRASH)
        assertTrue(queue.trash(setOf(mail)) is QueueResult.Queued)
        assertEquals(trash, db.pendingOpDao().forMail(mail).single().targetFolderId)
    }

    @Test fun deleteForeverOnlyInTrash() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val trash = db.folder("a", "Trash", FolderRole.TRASH)
        val outside = db.mail("a", inbox, "1")
        val inside = db.mail("a", trash, "2")
        val result = queue.deleteForever(setOf(outside, inside)) as QueueResult.Queued
        assertEquals(1, result.opIds.size)
        assertEquals(OpType.DELETE, db.pendingOpDao().byId(result.opIds.single())!!.type)
        assertTrue(db.pendingOpDao().forMail(outside).isEmpty())
    }

    @Test fun retapUpdatesTheSameAction() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val mail = db.mail("a", inbox, "1")
        queue.star(setOf(mail), true)
        val first = db.pendingOpDao().forMail(mail).single()
        queue.star(setOf(mail), false)
        val second = db.pendingOpDao().forMail(mail).single()
        assertEquals(first.id, second.id)
        assertEquals(first.revision + 1, second.revision)
        assertEquals(false, second.value)
    }

    @Test fun discardRemovesOnlyTheAction() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val mail = db.mail("a", inbox, "1")
        val id = (queue.markRead(setOf(mail), true) as QueueResult.Queued).opIds.single()
        queue.discard(id)
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
        assertNotNull(db.mailDao().byId(mail))
    }

    @Test fun moveToFolder() = runBlocking {
        for (kind in listOf(AccountKind.IMAP, AccountKind.GMAIL, AccountKind.OUTLOOK, AccountKind.POP3)) {
            val id = kind.name
            db.account(id, kind)
            val inbox = db.folder(id, "INBOX", FolderRole.INBOX)
            val own = db.folder(id, "Project", FolderRole.CUSTOM)
            val mail = db.mail(id, inbox, "1")
            sent.clear()
            val result = queue.moveTo(setOf(mail), own)
            assertEquals(kind.name, QueueResult.Queued(listOf(db.pendingOpDao().forMail(mail).single().id), setOf(FolderRole.CUSTOM), setOf(id)), result)
            val op = db.pendingOpDao().forMail(mail).single()
            assertEquals(OpType.MOVE, op.type)
            assertEquals(own, op.targetFolderId)
            assertEquals(listOf(id to UNDO_MILLIS), sent)
        }
    }

    @Test fun moveToFolderOfAnotherAccount() = runBlocking {
        db.account("a")
        db.account("b")
        val ia = db.folder("a", "INBOX", FolderRole.INBOX)
        val fa = db.folder("a", "Project", FolderRole.CUSTOM)
        val fb = db.folder("b", "Project", FolderRole.CUSTOM)
        val ma = db.mail("a", ia, "1")
        assertEquals(QueueResult.OtherAccount, queue.moveTo(setOf(ma), fb))
        // One mail of the other account is enough: nothing is queued at all.
        val mb = db.mail("b", fb, "2")
        assertEquals(QueueResult.OtherAccount, queue.moveTo(setOf(ma, mb), fa))
        assertEquals(0, db.accountDao().opCount("a") + db.accountDao().opCount("b"))
        assertTrue(sent.isEmpty())
    }

    @Test fun moveToTheCurrentFolderQueuesNothing() = runBlocking {
        db.account("a")
        val inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        val mail = db.mail("a", inbox, "1")
        assertEquals(QueueResult.Queued(emptyList()), queue.moveTo(setOf(mail), inbox))
        assertEquals(0, db.accountDao().opCount("a"))
        assertTrue(sent.isEmpty())
    }
}
