package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.mail.ActionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PendingOpRunnerTest {
    private lateinit var db: AppDatabase
    private val fake = FakeActions()
    private val events = RecordedEvents()
    private var now = 1_000_000L
    private var inbox = 0L
    private var trashId = 0L
    private lateinit var runner: PendingOpRunner
    private lateinit var queue: MailActions

    @Before fun setUp() = runBlocking {
        db = openOpDb()
        db.account("a")
        inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        db.folder("a", "Archive", FolderRole.ARCHIVE)
        trashId = db.folder("a", "Trash", FolderRole.TRASH)
        runner = PendingOpRunner(db, { if (it == AccountKind.IMAP) fake else null }, events) { now }
        queue = MailActions(db, { now }) { _, _ -> }
    }

    @After fun tearDown() { db.close() }

    private suspend fun readOf(id: Long) = db.mailDao().byId(id)!!.read

    @Test fun offlineReadStaysRead() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        fake.script = { ActionResult.RetryLater }
        queue.markRead(setOf(mail), true)
        runner.run("a")
        // The sync brings the server state: unread. The waiting action still covers it.
        db.mailDao().setFlags(mail, false, false)
        assertEquals(true, db.pendingOpDao().forMail(mail).single().value)
        fake.script = { ActionResult.Done }
        val result = runner.run("a")
        assertEquals(1, result.done)
        assertTrue(readOf(mail))
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
        assertEquals(true, fake.calls.last().value)
    }

    @Test fun tenRefusalsFail() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        fake.script = { ActionResult.Refused }
        val id = (queue.star(setOf(mail), true) as QueueResult.Queued).opIds.single()
        repeat(MAX_ATTEMPTS - 1) { assertEquals(0, runner.run("a").failed) }
        assertEquals(OpState.WAITING, db.pendingOpDao().byId(id)!!.state)
        assertEquals(1, runner.run("a").failed)
        val op = db.pendingOpDao().byId(id)!!
        assertEquals(OpState.FAILED, op.state)
        assertEquals(OpReason.REFUSED, op.reason)
        assertEquals(listOf(SyncWord.OP_FAILED), events.words)
        queue.retry(id)
        val again = db.pendingOpDao().byId(id)!!
        assertEquals(OpState.WAITING, again.state)
        assertEquals(0, again.attempts)
    }

    @Test fun aFailedMarkForgetsTheNumber() = runBlocking {
    val mail = db.mail("a", inbox, "5")
    db.folderDao().updateCursorsWithModSeq(inbox, 1, 5, 0, 6, 1, 1, 1, 77, 88)
    fake.script = { ActionResult.Refused }
    queue.markRead(setOf(mail), true)
    repeat(MAX_ATTEMPTS - 1) { runner.run("a") }
    // not failed yet: the number stays
    assertEquals(77L, db.folderDao().folder(inbox)!!.highestModSeq)
    assertEquals(1, runner.run("a").failed)
    val folder = db.folderDao().folder(inbox)!!
    assertNull(folder.highestModSeq)
    assertNull(folder.flagsFullAt)
}

@Test fun aMoveWithoutItsMailStaysVisibleAsFailed() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        val move = (queue.trash(setOf(mail)) as QueueResult.Queued).opIds.single()
        val read = (queue.markRead(setOf(mail), true) as QueueResult.Queued).opIds.single()
        db.mailDao().delete(mail)
        now += UNDO_MILLIS + 1

        val result = runner.run("a")

        val kept = db.pendingOpDao().byId(move)!!
        assertEquals(OpState.FAILED, kept.state)
        assertEquals(OpReason.NOT_FOUND, kept.reason)
        assertNull("a flag without its mail is moot", db.pendingOpDao().byId(read))
        assertEquals(1, result.failed)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun offlineNeverFails() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        fake.script = { ActionResult.RetryLater }
        val id = (queue.markRead(setOf(mail), true) as QueueResult.Queued).opIds.single()
        repeat(50) { runner.run("a") }
        val op = db.pendingOpDao().byId(id)!!
        assertEquals(OpState.WAITING, op.state)
        assertEquals(0, op.attempts)
        assertTrue(op.started)
        assertEquals(50, fake.calls.size)
        assertEquals(0, fake.calls.first().ref.knownAttempts)
        assertTrue(fake.calls.drop(1).all { it.ref.knownAttempts > 0 })
    }

    @Test fun needsLoginStops() = runBlocking {
        val m1 = db.mail("a", inbox, "1")
        val m2 = db.mail("a", inbox, "2")
        fake.script = { ActionResult.NeedsLogin }
        queue.markRead(setOf(m1, m2), true)
        val result = runner.run("a")
        assertEquals(1, fake.calls.size)
        assertTrue(result.needsLogin)
        assertEquals(2, result.waiting)
        assertEquals(0, result.done)
    }

    @Test fun lastTapWins() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.markRead(setOf(mail), true)
        val revisionBefore = db.pendingOpDao().forMail(mail).single().revision
        fake.script = { if (it.value == true) queue.markRead(setOf(mail), false); ActionResult.Done }
        runner.run("a")
        val op = db.pendingOpDao().forMail(mail).single()
        assertTrue(op.revision > revisionBefore)
        assertEquals(false, op.value)
        fake.script = { ActionResult.Done }
        runner.run("a")
        assertEquals(listOf<Boolean?>(true, false), fake.calls.map { it.value })
        assertFalse(readOf(mail))
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
    }

    @Test fun oneFailureDoesNotBlock() = runBlocking {
        val m1 = db.mail("a", inbox, "1")
        val m2 = db.mail("a", inbox, "2")
        queue.archive(setOf(m1, m2))
        now += UNDO_MILLIS
        var first = true
        fake.script = { if (first) { first = false; ActionResult.Gone } else ActionResult.Done }
        val result = runner.run("a")
        assertEquals(2, fake.calls.size)
        assertEquals(1, result.failed)
        assertEquals(1, result.done)
    }

    @Test fun goneFollowsTheRules() = runBlocking {
        val read = db.mail("a", inbox, "1")
        val star = db.mail("a", inbox, "2")
        val move = db.mail("a", inbox, "3")
        val del = db.mail("a", trashId, "4")
        queue.markRead(setOf(read), true)
        queue.star(setOf(star), true)
        queue.archive(setOf(move))
        queue.deleteForever(setOf(del))
        now += UNDO_MILLIS
        fake.script = { ActionResult.Gone }
        val result = runner.run("a")
        assertEquals(4, fake.calls.size)
        // A mail the server does not have: no action is dropped silently, READ and STAR fail like MOVE.
        assertEquals(1, result.done)
        assertEquals(3, result.failed)
        assertEquals(3, events.words.count { it == SyncWord.OP_FAILED })
        assertEquals(0, events.words.count { it == SyncWord.OP_MOOT })
        for (mail in listOf(read, star, move)) {
            val op = db.pendingOpDao().forMail(mail).single()
            assertEquals(OpState.FAILED, op.state)
            assertEquals(OpReason.NOT_FOUND, op.reason)
        }
        assertTrue(db.pendingOpDao().forMail(del).isEmpty())
        assertNull(db.mailDao().byId(del))
    }

    @Test fun undoInTime() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        val ids = (queue.archive(setOf(mail)) as QueueResult.Queued).opIds
        now += UNDO_MILLIS - 1
        val early = runner.run("a")
        assertEquals(0, fake.calls.size)
        assertEquals(1, early.waiting)
        assertEquals(Undone(1, 0), queue.undo(ids))
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())

        val other = db.mail("a", inbox, "6")
        val sent = (queue.archive(setOf(other)) as QueueResult.Queued).opIds
        now += UNDO_MILLIS
        runner.run("a")
        assertEquals(1, fake.calls.size)
        assertEquals("done", Undone(0, 0), queue.undo(sent))
    }

    @Test fun undoOfWhatTheServerHasNotConfirmed() = runBlocking {
        val mails = listOf("5", "6", "7").map { db.mail("a", inbox, it) }
        val ids = (queue.archive(mails.toSet()) as QueueResult.Queued).opIds
        val dao = db.pendingOpDao()
        dao.markStarted(ids[0], 1)
        dao.markStarted(ids[1], 1)
        dao.fail(ids[1], OpReason.REFUSED)
        assertEquals(Undone(back = 1, open = 2), queue.undo(ids))
        assertEquals("never dropped without a word", 2, mails.sumOf { dao.forMail(it).size })
    }

    @Test fun moveThenRead() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.archive(setOf(mail))
        queue.markRead(setOf(mail), true)
        now += UNDO_MILLIS
        runner.run("a")
        assertEquals(listOf("read", "move"), fake.calls.map { it.kind })
        assertEquals("Archive", fake.calls.last().target)
        assertNull(db.mailDao().byId(mail))
    }

    @Test fun successIsOneTransaction() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.markRead(setOf(mail), true)
        fake.script = { throw CancellationException("cut") }
        try { runner.run("a") } catch (e: CancellationException) { /* expected */ }
        assertNotNull(db.pendingOpDao().forMail(mail).singleOrNull())
        assertFalse(readOf(mail))
        fake.script = { ActionResult.Done }
        assertEquals(1, runner.run("a").done)
        assertTrue(readOf(mail))
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
        assertTrue(fake.calls.last().ref.knownAttempts > 0)
    }

    @Test fun kindsWithoutActions() = runBlocking {
        db.account("o", AccountKind.OUTLOOK)
        val f = db.folder("o", "INBOX", FolderRole.INBOX)
        val mail = db.mail("o", f, "1")
        queue.markRead(setOf(mail), true)
        val result = runner.run("o")
        assertEquals(1, result.waiting)
        assertEquals(0, result.done)
        assertEquals(1, db.pendingOpDao().forMail(mail).size)
    }

    private suspend fun deletedAfterAFailedRead(account: String, kind: AccountKind): Long {
        db.account(account, kind)
        val trash = db.folder(account, "Trash", FolderRole.TRASH)
        val mail = db.mail(account, trash, "1")
        queue.markRead(setOf(mail), true)
        db.pendingOpDao().failWaitingForMail(mail, OpReason.REFUSED)
        queue.deleteForever(setOf(mail))
        now += 10 * 60 * 1000L
        PendingOpRunner(db, { fake }, events) { now }.run(account)
        return mail
    }

    @Test fun outlookDeleteLeavesNoGhost() = runBlocking {
        val mail = deletedAfterAFailedRead("o", AccountKind.OUTLOOK)
        assertNull(db.mailDao().byId(mail))
    }

    @Test fun imapDeleteKeepsItsDetachedRow() = runBlocking {
        val mail = deletedAfterAFailedRead("i", AccountKind.IMAP)
        assertNull(db.mailDao().byId(mail)!!.remoteId)
    }

    @Test fun detachedMailIsNotSent() = runBlocking {
        val mail = db.mail("a", inbox, null)
        queue.markRead(setOf(mail), true)
        val result = runner.run("a")
        assertEquals(0, fake.calls.size)
        assertEquals(1, result.waiting)
    }

    @Test fun refCarriesTheMailAddress() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.markRead(setOf(mail), true)
        runner.run("a")
        val ref = fake.calls.single().ref
        assertEquals("INBOX", ref.folderPath)
        assertEquals("5", ref.remoteId)
        assertEquals("m5", ref.messageId)
    }

    @Test fun retryLaterSkipsToTheNextMail() = runBlocking {
        val m1 = db.mail("a", inbox, "1")
        val m2 = db.mail("a", inbox, "2")
        queue.markRead(setOf(m1), true)
        queue.archive(setOf(m1))
        queue.markRead(setOf(m2), true)
        now += UNDO_MILLIS
        fake.script = { if (it.ref.remoteId == "1") ActionResult.RetryLater else ActionResult.Done }
        val result = runner.run("a")
        // READ of mail 1 waits, so its MOVE is not sent out of order; mail 2 goes on.
        assertEquals(listOf("1:read", "2:read"), fake.calls.map { it.ref.remoteId + ":" + it.kind })
        assertEquals(1, result.done)
        assertEquals(2, result.waiting)
        assertFalse(result.needsLogin)
    }

    @Test fun oneThrowingActionDoesNotBlock() = runBlocking {
        val m1 = db.mail("a", inbox, "1")
        val m2 = db.mail("a", inbox, "2")
        queue.markRead(setOf(m1, m2), true)
        fake.script = { if (it.ref.remoteId == "1") error("broken") else ActionResult.Done }
        val result = runner.run("a")
        assertEquals(2, fake.calls.size)
        assertEquals(1, result.done)
    }

    @Test fun networkErrorEndsTheRun() = runBlocking {
        val m1 = db.mail("a", inbox, "1")
        val m2 = db.mail("a", inbox, "2")
        queue.markRead(setOf(m1, m2), true)
        fake.script = { throw java.io.IOException("down") }
        val result = runner.run("a")
        assertEquals(1, fake.calls.size)
        assertEquals(2, result.waiting)
    }

    @Test fun staleOpIsNotStarted() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        val id = (queue.markRead(setOf(mail), true) as QueueResult.Queued).opIds.single()
        val op = db.pendingOpDao().byId(id)!!
        queue.markRead(setOf(mail), false)
        assertEquals(0, db.pendingOpDao().markStarted(id, op.revision))
        assertFalse(db.pendingOpDao().byId(id)!!.started)
        queue.discard(id)
        assertEquals(0, db.pendingOpDao().markStarted(id, op.revision + 1))
    }

    @Test fun moveKeepsTheOtherActions() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        fake.script = { queue.markRead(setOf(mail), true); ActionResult.Done }
        runner.run("a")
        val left = db.pendingOpDao().forMail(mail)
        assertEquals(listOf(com.prudii.mail.data.db.OpType.READ), left.map { it.type })
        assertNotNull(db.mailDao().byId(mail))
    }

    @Test fun moveKeepsAFailedAction() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.markRead(setOf(mail), true)
        val readId = db.pendingOpDao().forMail(mail).single().id
        db.pendingOpDao().fail(readId, OpReason.REFUSED)
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        runner.run("a")
        assertEquals(OpState.FAILED, db.pendingOpDao().byId(readId)!!.state)
    }

    @Test fun movedKeepsRow() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        val archive = db.folderDao().folders("a").first { it.role == FolderRole.ARCHIVE }.id
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        fake.script = { call ->
            if (call.kind == "move") queue.markRead(setOf(mail), true)
            if (call.kind == "move") ActionResult.Moved("B") else ActionResult.Done
        }
        val result = runner.run("a")
        assertEquals(1, result.done)
        val row = db.mailDao().byId(mail)!!
        assertEquals(archive, row.folderId)
        assertEquals("B", row.remoteId)
        assertEquals(listOf(com.prudii.mail.data.db.OpType.READ), db.pendingOpDao().forMail(mail).map { it.type })

        fake.calls.clear()
        runner.run("a")
        val ref = fake.calls.single().ref
        assertEquals("B", ref.remoteId)
        assertEquals("Archive", ref.folderPath)
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
    }

    @Test fun movedMeetsARowThatSyncStored() = runBlocking {
        val mail = db.mail("a", inbox, "5")
        val archive = db.folderDao().folders("a").first { it.role == FolderRole.ARCHIVE }.id
        val twin = db.mail("a", archive, "B")
        queue.star(setOf(twin), true)
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        fake.script = { if (it.kind == "move") ActionResult.Moved("B") else ActionResult.RetryLater }
        runner.run("a")
        assertNull(db.mailDao().byId(twin))
        val row = db.mailDao().byId(mail)!!
        assertEquals(archive, row.folderId)
        assertEquals("B", row.remoteId)
        assertEquals(listOf(com.prudii.mail.data.db.OpType.STAR), db.pendingOpDao().forMail(mail).map { it.type })
    }

    @Test fun doneMoveAsBefore()= runBlocking {
        val mail = db.mail("a", inbox, "5")
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        fake.script = { ActionResult.Done }
        assertEquals(1, runner.run("a").done)
        assertNull(db.mailDao().byId(mail))
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
    }

    @Test fun pauseEndsRun() = runBlocking {
        val mails = listOf("1", "2", "3").map { db.mail("a", inbox, it) }
        mails.forEach { queue.markRead(setOf(it), true) }
        fake.script = { ActionResult.Pause(5_000) }
        val result = runner.run("a")
        assertEquals(1, fake.calls.size)
        assertEquals(5_000L, result.notBefore)
        assertEquals(3, result.waiting)
        assertEquals(0, result.done)
        assertEquals(0, result.failed)
        mails.forEach { assertEquals(0, db.pendingOpDao().forMail(it).single().attempts) }
    }
}
