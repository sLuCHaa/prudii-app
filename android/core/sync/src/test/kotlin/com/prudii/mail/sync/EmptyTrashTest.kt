package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.mail.ActionResult
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Emptying the trash: the queue, the runner and the fake of the server; never a folder that is not a trash. */
@RunWith(RobolectricTestRunner::class)
class EmptyTrashTest {
    private lateinit var db: AppDatabase
    private val fake = FakeActions()
    private val events = RecordedEvents()
    private var now = 1_000_000L
    private val sent = mutableListOf<Pair<String, Long>>()
    private var inbox = 0L
    private var archive = 0L
    private var spam = 0L
    private var trash = 0L
    private lateinit var runner: PendingOpRunner
    private lateinit var queue: MailActions

    @Before fun setUp() = runBlocking {
        db = openOpDb()
        db.account("a")
        inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        archive = db.folder("a", "Archive", FolderRole.ARCHIVE)
        spam = db.folder("a", "Spam", FolderRole.SPAM)
        trash = db.folder("a", "Trash", FolderRole.TRASH)
        runner = PendingOpRunner(db, { if (it == AccountKind.IMAP) fake else null }, events) { now }
        queue = MailActions(db, { now }) { a, d -> sent += a to d }
    }

    @After fun tearDown() { db.close() }

    @Test fun onlyTheTrashIsEmptiedEvenIfOtherFoldersAreAsked() = runBlocking {
        val kept = listOf(db.mail("a", inbox, "1"), db.mail("a", archive, "2"), db.mail("a", spam, "3"))
        val gone = listOf(db.mail("a", trash, "4"), db.mail("a", trash, "5"))
        val result = queue.emptyTrash(setOf(inbox, archive, spam, trash)) as QueueResult.Queued
        assertEquals(1, result.opIds.size)
        assertEquals(setOf("a"), result.accounts)
        val op = db.pendingOpDao().byId(result.opIds.single())!!
        assertEquals(OpType.EMPTY_TRASH, op.type)
        assertEquals(trash, op.targetFolderId)
        assertEquals(listOf("a" to 0L), sent)

        runner.run("a")
        // One request, for the trash and for nothing else.
        assertEquals(listOf("empty"), fake.calls.map { it.kind })
        assertEquals("Trash", fake.calls.single().ref.folderPath)
        for (id in gone) assertNull(db.mailDao().byId(id))
        for (id in kept) assertNotNull(db.mailDao().byId(id))
        assertEquals(0, db.accountDao().opCount("a"))
    }

    @Test fun nothingIsQueuedForFoldersThatAreNoTrash() = runBlocking {
        db.mail("a", inbox, "1")
        val result = queue.emptyTrash(setOf(inbox, archive, spam, 9_999L)) as QueueResult.Queued
        assertTrue(result.opIds.isEmpty())
        assertEquals(0, db.accountDao().opCount("a"))
        assertTrue(sent.isEmpty())
        runner.run("a")
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun anotherAccountsTrashIsLeftAloneIfNotAsked() = runBlocking {
        db.account("b")
        val trashB = db.folder("b", "Trash", FolderRole.TRASH)
        val mailB = db.mail("b", trashB, "1")
        val mailA = db.mail("a", trash, "1")
        queue.emptyTrash(setOf(trash))
        runner.run("a")
        assertNull(db.mailDao().byId(mailA))
        assertNotNull(db.mailDao().byId(mailB))
        assertEquals(0, db.accountDao().opCount("b"))
    }

    @Test fun aSharedTrashEmptiesEveryAccountOnItsOwn() = runBlocking {
        db.account("b")
        val trashB = db.folder("b", "Trash", FolderRole.TRASH)
        val mailA = db.mail("a", trash, "1")
        val mailB = db.mail("b", trashB, "1")
        val result = queue.emptyTrash(setOf(trash, trashB)) as QueueResult.Queued
        assertEquals(2, result.opIds.size)
        assertEquals(setOf("a", "b"), result.accounts)
        runner.run("a")
        assertNull(db.mailDao().byId(mailA))
        // The other account is not run here: its mails wait for its own run.
        assertNotNull(db.mailDao().byId(mailB))
    }

    @Test fun withoutNetworkTheActionWaitsAndThenGoesThrough() = runBlocking {
        val mail = db.mail("a", trash, "1")
        queue.emptyTrash(setOf(trash))
        fake.script = { throw IOException("offline") }
        val offline = runner.run("a")
        assertEquals(0, offline.done)
        assertEquals(1, offline.waiting)
        assertNotNull(db.mailDao().byId(mail))
        fake.script = { ActionResult.Done }
        val online = runner.run("a")
        assertEquals(1, online.done)
        assertNull(db.mailDao().byId(mail))
    }

    @Test fun aBusyServerKeepsTheActionWaiting() = runBlocking {
        val mail = db.mail("a", trash, "1")
        queue.emptyTrash(setOf(trash))
        fake.script = { ActionResult.RetryLater }
        val result = runner.run("a")
        assertEquals(1, result.waiting)
        assertEquals(0, result.failed)
        assertNotNull(db.mailDao().byId(mail))
    }

    @Test fun refusalsEndInAFailedActionThatIsShown() = runBlocking {
        val mail = db.mail("a", trash, "1")
        queue.emptyTrash(setOf(trash))
        fake.script = { ActionResult.Refused }
        var failed = 0
        repeat(MAX_ATTEMPTS) { failed += runner.run("a").failed }
        assertEquals(1, failed)
        assertEquals(1, events.words.count { it == SyncWord.OP_FAILED })
        // The mails stay: nothing was deleted on the server.
        assertNotNull(db.mailDao().byId(mail))
        val shown = db.pendingOpDao().failed().first().single()
        assertEquals(OpType.EMPTY_TRASH, shown.type)
        assertTrue(shown.mailExists)
        assertEquals(FolderRole.TRASH, shown.sourceRole)
        // Trying again starts from the start.
        queue.retry(shown.id)
        fake.script = { ActionResult.Done }
        runner.run("a")
        assertNull(db.mailDao().byId(mail))
    }

    @Test fun aMailTakenOutOfTheTrashIsNotEmptiedWithTheRest() = runBlocking {
        val back = db.mail("a", trash, "1")
        val gone = db.mail("a", trash, "2")
        queue.moveTo(setOf(back), inbox)
        queue.emptyTrash(setOf(trash))
        // The move still has its time for undo: the folder is not emptied before it has left.
        runner.run("a")
        assertTrue(fake.calls.isEmpty())
        now += UNDO_MILLIS
        fake.script = { if (it.kind == "move") ActionResult.Moved("77") else ActionResult.Done }
        runner.run("a")
        assertEquals(listOf("move", "empty"), fake.calls.map { it.kind })
        assertEquals(inbox, db.mailDao().byId(back)!!.folderId)
        assertNull(db.mailDao().byId(gone))
    }

    @Test fun aPop3TrashIsDeletedMailByMailOnTheDevice() = runBlocking {
        db.account("p", AccountKind.POP3)
        val pinbox = db.folder("p", "INBOX", FolderRole.INBOX)
        val ptrash = db.folder("p", "TRASH", FolderRole.TRASH)
        val kept = db.mail("p", pinbox, "1")
        val one = db.mail("p", ptrash, "2")
        val two = db.mail("p", ptrash, "3")
        val result = queue.emptyTrash(setOf(ptrash, pinbox)) as QueueResult.Queued
        assertEquals(2, result.opIds.size)
        assertTrue(db.pendingOpDao().forMail(kept).isEmpty())
        for (id in listOf(one, two)) {
            val op = db.pendingOpDao().forMail(id).single()
            assertEquals(OpState.WAITING, op.state)
            assertEquals(OpType.DELETE, op.type)
        }
    }
}
