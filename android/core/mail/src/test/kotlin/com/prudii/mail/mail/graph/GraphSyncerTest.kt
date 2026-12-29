package com.prudii.mail.mail.graph

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.TroubleSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L
private const val SECOND = 1000L
private const val MINUTE = 60 * SECOND
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

private class Tokens : TokenProvider {
    var result: TokenResult = TokenResult.Ok("token")
    val refused = mutableListOf<TokenUse>()
    override suspend fun token(accountId: String, use: TokenUse) = result
    override suspend fun refused(accountId: String, use: TokenUse) { refused += use }
}

private class FullDiskStore(db: AppDatabase) : MailStore(db) {
    var failAtPage = -1
    var pages = 0
    override suspend fun putAccountPage(folder: FolderEntity, mails: List<NewMail>, seenAt: Long, announce: Boolean): List<Long> {
        pages++
        if (pages == failAtPage) throw SQLiteFullException("full")
        return super.putAccountPage(folder, mails, seenAt, announce)
    }
}

@RunWith(RobolectricTestRunner::class)
class GraphSyncerTest {
    private lateinit var db: AppDatabase
    private lateinit var store: FullDiskStore
    private val box = FakeGraphMailbox()
    private val tokens = Tokens()
    private var now = NOW
    private val troubles = mutableListOf<ConnectionTrouble>()
    private lateinit var syncer: GraphSyncer
    private val steps = mutableListOf<FolderStep>()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("graph-syncer.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "graph-syncer.db").allowMainThreadQueries().build()
        store = FullDiskStore(db)
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.OUTLOOK, "a", 0, 0)) }
        box.folder("INBOX", "Inbox", wellKnown = "inbox")
        syncer = GraphSyncer(GraphCalls(tokens, box), store, db, { now }, { troubles += it }, { steps += it })
    }

    @After fun tearDown() { db.close() }

    /** A fetch as the account syncer ends it: what was reported is announced. */
    private fun sync() = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }
    private fun syncCore() = runBlocking { syncer.sync("a", FetchScope.CORE).also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }
    private fun syncKeepingMarks() = runBlocking { syncer.sync("a") }
    private fun marked() = runBlocking { store.unannounced("a") }
    private fun folder(path: String) = runBlocking { db.folderDao().folders("a").first { it.path == path } }
    private fun remoteIds(path: String): List<String> = runBlocking {
        db.query("SELECT remoteId FROM mails WHERE folderId = ?", arrayOf(folder(path).id)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }
    private fun rowId(path: String, remoteId: String) = runBlocking { db.mailDao().byRemote(folder(path).id, remoteId)!!.id }
    private fun totalRows() = runBlocking { db.accountDao().mailCount("a") }
    private fun older(path: String = "INBOX") = runBlocking { syncer.loadOlder("a", folder(path).id) }

    private fun addOp(mailId: Long, type: OpType = OpType.READ) = runBlocking {
        db.accountDao().insertOp(
            PendingOpEntity(
                accountId = "a", mailId = mailId, type = type, value = true, targetFolderId = null, revision = 1, started = false,
                attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
            ),
        )
    }
    private fun ops(mailId: Long) = runBlocking { db.pendingOpDao().forMail(mailId) }

    /** [count] mails, one hour apart, newest first in time. */
    private fun fill(path: String, count: Int) = repeat(count) { box.add(path, NOW - HOUR * (it + 1)) }

    @Test fun firstRunLoads90Days() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY, id = "young")
        box.add("INBOX", NOW - 89 * DAY, id = "edge")
        box.add("INBOX", NOW - 91 * DAY, id = "old")
        box.add("PROJ", NOW - 2 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(setOf("young", "edge"), remoteIds("INBOX").toSet())
        // The inbox goes first although it is listed after the other folder.
        assertEquals("INBOX", box.deltaCalls.first().first)
        assertEquals(listOf("INBOX", "PROJ"), box.deltaCalls.map { it.first })
        val inbox = folder("INBOX")
        assertEquals(1L, inbox.syncedUpTo)
        assertEquals(0L, inbox.backfillTo)
        assertTrue(inbox.syncLink!!.startsWith("d|"))
    }

    @Test fun openFoldersGetOneStepWithoutNumbers() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 2 * DAY)
        sync()
        assertEquals(listOf(folder("INBOX").id, folder("PROJ").id), steps.map { it.folderId })
        assertTrue(steps.all { it.accountId == "a" && it.loaded == null && it.total == null })
    }

    @Test fun finishedFoldersGetNoStep() {
        box.add("INBOX", NOW - 1 * DAY)
        sync()
        steps.clear()
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        sync()
        assertTrue(steps.isEmpty())
    }

    @Test fun abortAndResume() {
        fill("INBOX", 125)
        var calls = 0
        box.hook = { if (it == "delta:INBOX" && ++calls == 3) throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(50, remoteIds("INBOX").size)
        val open = folder("INBOX")
        assertEquals(1L, open.backfillTo)
        assertNotNull(open.syncLink)
        box.hook = {}
        assertEquals(SyncResult.Ok(0), sync())
        // The failed call and the next run asked with the same stored link.
        assertEquals(box.deltaCalls[2].second, box.deltaCalls[3].second)
        assertEquals(open.syncLink, box.deltaCalls[3].second)
        val ids = remoteIds("INBOX")
        assertEquals(125, ids.size)
        assertEquals(125, ids.toSet().size)
        assertEquals(0L, folder("INBOX").backfillTo)
    }

    @Test fun newMailsCount() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("INBOX", now - 8 * MINUTE, read = true)
        assertEquals(SyncResult.Ok(2), sync())
        now += HOUR
        box.add("PROJ", now - 10 * MINUTE)
        box.add("PROJ", now - 9 * MINUTE)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(2 + 3 + 2, totalRows())
    }

    private fun movedSetUp(): Pair<Long, String> {
        box.folder("PROJ", "Project")
        val moving = box.add("INBOX", NOW - 1 * DAY)
        box.add("INBOX", NOW - 2 * DAY)
        box.add("PROJ", NOW - 3 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        val id = rowId("INBOX", moving)
        addOp(id)
        now += HOUR
        return id to moving
    }

    private fun assertMovedOnce(id: Long, remote: String) {
        assertEquals(3, totalRows())
        assertEquals(1, remoteIds("PROJ").count { it == remote })
        assertEquals(id, rowId("PROJ", remote))
        assertEquals(1, ops(id).size)
        assertEquals(OpState.WAITING, ops(id).single().state)
    }

    @Test fun movedOnPcTargetFirst() {
        val (id, remote) = movedSetUp()
        box.move(remote, "PROJ")
        assertEquals(SyncResult.Ok(0), runBlocking { syncer.syncFolder("a", folder("PROJ").id) })
        // The row is in its new folder already when the old one reports the mail as removed.
        assertEquals(SyncResult.Ok(0), sync())
        assertMovedOnce(id, remote)
    }

    @Test fun movedOnPcSourceFirst() {
        val (id, remote) = movedSetUp()
        box.move(remote, "PROJ")
        assertEquals(SyncResult.Ok(0), sync())
        assertMovedOnce(id, remote)
    }

    @Test fun movedIntoSkippedFolder() {
        val (id, remote) = movedSetUp()
        box.freezeCounts()
        box.move(remote, "PROJ")
        val before = box.deltaCalls.size
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf("INBOX"), box.deltaCalls.drop(before).map { it.first })
        assertEquals(id, rowId("PROJ", remote))
        assertEquals(1, ops(id).size)
        assertEquals(3, totalRows())
    }

    @Test fun movedIntoAFolderNobodyListsIsGone() {
        val (id, remote) = movedSetUp()
        // Recoverable Items and the like: neither listed nor hidden by name.
        box.move(remote, "RECOVER")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(2, totalRows())
        assertTrue(remote !in remoteIds("INBOX"))
        assertTrue(folder("INBOX").syncLink!!.startsWith("d|"))
        val op = ops(id).singleOrNull()
        assertTrue(op == null || (op.state == OpState.FAILED && op.reason == OpReason.NOT_FOUND))
        // Not endlessly: the next run is quiet.
        assertEquals(SyncResult.Ok(0), sync())
    }

    @Test fun deletedOnPc() {
        val kept = box.add("INBOX", NOW - 1 * DAY)
        val plain = box.add("INBOX", NOW - 2 * DAY)
        val withOp = box.add("INBOX", NOW - 3 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        val opMail = rowId("INBOX", withOp)
        val opId = addOp(opMail)
        now += HOUR
        box.delete(plain)
        box.delete(withOp)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf(kept), remoteIds("INBOX"))
        val op = runBlocking { db.pendingOpDao().byId(opId)!! }
        assertEquals(OpState.FAILED, op.state)
        assertEquals(OpReason.NOT_FOUND, op.reason)
    }

    @Test fun lookupFails() {
        val mail = box.add("INBOX", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        val link = folder("INBOX").syncLink
        now += HOUR
        box.delete(mail)
        box.hook = { if (it == "places") throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(listOf(mail), remoteIds("INBOX"))
        assertEquals(link, folder("INBOX").syncLink)
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
        box.hook = {}
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(remoteIds("INBOX").isEmpty())
    }

    private fun expireSetUp(): Pair<String, Long> {
        fill("INBOX", 300)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(300, totalRows())
        val withOp = "m7"
        val id = rowId("INBOX", withOp)
        addOp(id)
        now += HOUR
        box.expire()
        box.delete("m5")
        return withOp to id
    }

    @Test fun expired410() {
        val (withOp, id) = expireSetUp()
        box.add("INBOX", now - 10 * MINUTE, id = "fresh")
        // A round after a lost link announces nothing: its mails are stored as announced.
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(300, totalRows())
        assertEquals(id, rowId("INBOX", withOp))
        assertEquals(1, ops(id).size)
        assertTrue("m5" !in remoteIds("INBOX"))
        assertNull(folder("INBOX").reloadSince)
        assertTrue(folder("INBOX").syncLink!!.startsWith("d|"))
    }

    @Test fun expired410WithoutNewMail() {
        val (withOp, id) = expireSetUp()
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(299, totalRows())
        assertEquals(id, rowId("INBOX", withOp))
        assertEquals(1, ops(id).size)
    }

    @Test fun expiredAndAborted() {
        val (withOp, id) = expireSetUp()
        var calls = 0
        // The first call is the dead link, then two pages of the new round.
        box.hook = { if (it == "delta:INBOX" && ++calls == 3) throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(300, totalRows())
        assertNotNull(folder("INBOX").reloadSince)
        assertNotNull(folder("INBOX").syncLink)
        box.hook = {}
        assertEquals(SyncResult.Ok(0), sync())
        val expected = (1..300).map { "m$it" }.toSet() - "m5"
        assertEquals(expected, remoteIds("INBOX").toSet())
        assertEquals(id, rowId("INBOX", withOp))
        assertNull(folder("INBOX").reloadSince)
    }

    @Test fun expired410DeletedWithWaitingAction() {
        val (_, _) = expireSetUp()
        val opId = addOp(rowId("INBOX", "m5"))
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue("m5" !in remoteIds("INBOX"))
        val op = runBlocking { db.pendingOpDao().byId(opId)!! }
        assertEquals(OpState.FAILED, op.state)
        assertEquals(OpReason.NOT_FOUND, op.reason)
    }

    @Test fun busySideFolderAfterInboxKeepsCount() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("PROJ", now - 8 * MINUTE)
        box.hook = { if (it == "delta:PROJ") throw GraphBusyException(120) }
        assertEquals(SyncResult.Ok(2), sync())
        box.hook = {}
        now += HOUR
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(1 + 1 + 2 + 1, totalRows())
    }

    @Test fun abortedInboxRoundKeepsCount() {
        box.add("INBOX", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        repeat(125) { box.add("INBOX", now - (it + 1) * 1000L) }
        var calls = 0
        box.hook = { if (it == "delta:INBOX" && ++calls == 3) throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, sync())
        box.hook = {}
        assertEquals(SyncResult.Ok(125), sync())
    }

    @Test fun busy429() {
        fill("INBOX", 125)
        var calls = 0
        box.hook = { if (it == "delta:INBOX" && ++calls == 3) throw GraphBusyException(120) }
        assertEquals(SyncResult.RetryLater(NOW + 120_000), sync())
        assertEquals(50, remoteIds("INBOX").size)
        assertNotNull(folder("INBOX").syncLink)
    }

    @Test fun oneFolderFails() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        val newInProject = box.add("PROJ", now - 10 * MINUTE)
        box.hook = { if (it == "delta:INBOX") throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, sync())
        // The other folder is current although the inbox failed.
        assertTrue(newInProject in remoteIds("PROJ"))
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
    }

    @Test fun sideFolderFails() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("PROJ", now - 10 * MINUTE)
        box.hook = { if (it == "delta:PROJ") throw GraphUnavailableException(ConnectionTrouble.UNREACHABLE) }
        assertEquals(SyncResult.Ok(2), sync())
        assertEquals(listOf(ConnectionTrouble.UNREACHABLE), troubles)
    }

    @Test fun unchangedFoldersAreSkipped() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        fun projectCalls() = box.deltaCalls.count { it.first == "PROJ" }
        assertEquals(1, projectCalls())
        now = NOW + 59 * MINUTE
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(1, projectCalls())
        now = NOW + 61 * MINUTE
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(2, projectCalls())
        // The inbox is asked every time.
        assertEquals(3, box.deltaCalls.count { it.first == "INBOX" })
    }

    @Test fun noArchiveFolder() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        val roles = runBlocking { db.folderDao().folders("a") }.associate { it.path to it.role }
        assertEquals(mapOf("INBOX" to FolderRole.INBOX, "PROJ" to FolderRole.CUSTOM), roles)
    }

    @Test fun rolesAndHiddenFolders() {
        box.folder("ARCH", "Archiv", wellKnown = "archive")
        box.folder("SENT", "Gesendet", wellKnown = "sentitems")
        box.folder("OUT", "Postausgang", wellKnown = "outbox")
        box.folder("CONV", "Aufgezeichnete Unterhaltungen", wellKnown = "conversationhistory")
        box.folder("SYNC", "Synchronisierungsprobleme", wellKnown = "syncissues")
        box.folder("SYNC1", "Konflikte", parent = "SYNC")
        box.folder("SEARCH", "Search Folders", wellKnown = "searchfolders")
        box.folder("PROJ", "Project")
        box.folder("SUB", "Sub", parent = "PROJ")
        assertEquals(SyncResult.Ok(0), sync())
        val roles = runBlocking { db.folderDao().folders("a") }.associate { it.path to it.role }
        assertEquals(
            mapOf(
                "INBOX" to FolderRole.INBOX, "ARCH" to FolderRole.ARCHIVE, "SENT" to FolderRole.SENT,
                "PROJ" to FolderRole.CUSTOM, "SUB" to FolderRole.CUSTOM,
            ),
            roles,
        )
    }

    @Test fun loadOlder() {
        fill("INBOX", 10)
        // 450 older mails; the ones at 199, 200 and 201 arrived in the same second, at the border of the first 200.
        repeat(450) { i ->
            val at = if (i in 199..201) 199 else i
            box.add("INBOX", NOW - 100 * DAY - at * SECOND, id = "o%03d".format(i))
        }
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(10, totalRows())
        assertEquals(OlderResult.LOADED, older())
        assertEquals(210, totalRows())
        assertEquals(OlderResult.LOADED, older())
        assertEquals(410, totalRows())
        assertEquals(OlderResult.LOADED, older())
        assertEquals(460, totalRows())
        assertEquals(OlderResult.NONE_LEFT, older())
        val ids = remoteIds("INBOX")
        assertEquals(460, ids.toSet().size)
    }

    @Test fun clockGoingBackDoesNotLoseMails() {
        box.add("INBOX", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        // The device clock jumps back past the last check: the count does not depend on it.
        now -= 3 * HOUR
        box.add("INBOX", NOW - 2 * HOUR)
        box.add("INBOX", NOW - 1 * HOUR)
        assertEquals(SyncResult.Ok(2), sync())
        assertEquals(SyncResult.Ok(0), sync())
    }

    @Test fun movedMailsAreNotCounted() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        val moving = box.add("PROJ", now + MINUTE)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.move(moving, "INBOX")
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(moving in remoteIds("INBOX"))
    }

    @Test fun newMailOfAbortedRunSurvivesCancellation() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("PROJ", now - 8 * MINUTE)
        // The time limit hits in the side folder after the inbox is stamped.
        box.hook = { if (it == "delta:PROJ") throw CancellationException("cancelled") }
        try {
            sync()
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // as it should be
        }
        box.hook = {}
        now += HOUR
        assertEquals(SyncResult.Ok(2), sync())
        assertEquals(SyncResult.Ok(0), sync())
    }

    @Test fun openingFolderLeavesMarksForTheRun() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 1 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("PROJ", now - 8 * MINUTE)
        box.hook = { if (it == "delta:PROJ") throw CancellationException("cancelled") }
        try {
            sync()
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // as it should be
        }
        box.hook = {}
        // The user opens the inbox: it reports nothing and must not use up the marks.
        assertEquals(SyncResult.Ok(0), runBlocking { syncer.syncFolder("a", folder("INBOX").id) })
        now += HOUR
        assertEquals(SyncResult.Ok(2), sync())
    }

    @Test fun editedDraftIsUpdated() {
        box.folder("DRAFTS", "Entwürfe", wellKnown = "drafts")
        val draft = box.add("DRAFTS", NOW - 1 * DAY)
        val other = box.add("DRAFTS", NOW - 2 * DAY)
        assertEquals(SyncResult.Ok(0), sync())
        val id = rowId("DRAFTS", draft)
        val otherId = rowId("DRAFTS", other)
        addOp(id)
        // Counts do not change on an edit: the folder is looked at by the hourly check.
        now += 2 * HOUR
        box.edit(draft, "edited at the pc")
        assertEquals(SyncResult.Ok(0), sync())
        val row = runBlocking { db.mailDao().byId(id)!! }
        assertEquals("edited at the pc", row.subject)
        assertEquals("edited at the pc", runBlocking { db.mailDao().bodyOf(id)!!.subject })
        assertEquals("subject $other", runBlocking { db.mailDao().byId(otherId)!!.subject })
        assertEquals(1, ops(id).size)
    }

    @Test fun olderBoundIgnoresMovedInMails() {
        box.folder("PROJ", "Project")
        repeat(3) { box.add("INBOX", NOW - HOUR * (it + 1)) }
        box.add("INBOX", NOW - 95 * DAY, id = "between")
        val far = box.add("PROJ", NOW - 100 * DAY, id = "far")
        assertEquals(SyncResult.Ok(0), sync())
        assertNotNull(folder("INBOX").olderBound)
        assertEquals(OlderResult.LOADED, older("PROJ"))
        assertTrue(far in remoteIds("PROJ"))
        // A mail far back moves into the inbox; the mail between must stay loadable.
        box.move(far, "INBOX")
        now += HOUR
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(far in remoteIds("INBOX"))
        assertEquals(OlderResult.LOADED, older())
        assertTrue("between" in remoteIds("INBOX"))
    }

    @Test fun moreThan5000() {
        box.pageSize = 500
        repeat(5300) { box.add("INBOX", NOW - SECOND * (it + 1)) }
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(5000, totalRows())
        assertEquals(0L, folder("INBOX").backfillTo)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(5200, totalRows())
        assertEquals(OlderResult.LOADED, older())
        assertEquals(5300, totalRows())
        assertEquals(OlderResult.NONE_LEFT, older())
        assertEquals(5300, remoteIds("INBOX").toSet().size)
    }

    @Test fun loadOlderNeedsAFirstRound() {
        val id = runBlocking { store.putFolders("a", listOf(RemoteFolder("INBOX", "Inbox", FolderRole.INBOX, true))).single().id }
        assertEquals(OlderResult.FAILED, runBlocking { syncer.loadOlder("a", id) })
    }

    @Test fun fullDisk() {
        fill("INBOX", 125)
        store.failAtPage = 3
        assertEquals(SyncResult.Failed, sync())
        assertEquals(50, remoteIds("INBOX").size)
        // The link stands where page 2 left it: the call that failed asked with it.
        assertEquals(box.deltaCalls[2].second, folder("INBOX").syncLink)
        store.failAtPage = -1
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(125, remoteIds("INBOX").size)
    }

    @Test fun cancellationIsPassedOn() {
        box.add("INBOX", NOW - DAY)
        box.hook = { if (it == "delta:INBOX") throw CancellationException("cancelled") }
        try {
            sync()
            fail("expected a cancellation")
        } catch (_: CancellationException) {
            // as it should be
        }
    }

    @Test fun loginRefusedTwice() {
        box.add("INBOX", NOW - DAY)
        box.hook = { if (it == "delta:INBOX") throw GraphLoginException() }
        assertEquals(SyncResult.NeedsLogin, sync())
        assertEquals(listOf(TokenUse.GRAPH), tokens.refused)
        assertEquals(listOf("INBOX", "INBOX"), box.deltaCalls.map { it.first })
    }

    @Test fun loginRenewedOnce() {
        box.add("INBOX", NOW - DAY)
        var first = true
        box.hook = { if (it == "delta:INBOX" && first) { first = false; throw GraphLoginException() } }
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf(TokenUse.GRAPH), tokens.refused)
    }

    @Test fun noTokenIsLoginOrTrouble() {
        tokens.result = TokenResult.NeedsLogin
        assertEquals(SyncResult.NeedsLogin, sync())
        tokens.result = TokenResult.Offline
        assertEquals(SyncResult.Failed, sync())
        assertEquals(listOf(ConnectionTrouble.UNREACHABLE), troubles)
    }

    @Test fun markedForAllKinds() {
        box.add("INBOX", NOW - 1 * DAY)
        sync()
        now += HOUR
        box.add("INBOX", now - 10 * MINUTE)
        box.add("INBOX", now - 9 * MINUTE)
        box.add("INBOX", now - 8 * MINUTE, read = true)
        assertEquals(SyncResult.Ok(2), syncKeepingMarks())
        assertEquals(2, marked().size)
    }

    @Test fun abortKeepsMarks() {
        box.add("INBOX", NOW - 1 * DAY)
        sync()
        now += HOUR
        repeat(125) { box.add("INBOX", now - (it + 1) * 1000L) }
        var calls = 0
        box.hook = { if (it == "delta:INBOX" && ++calls == 3) throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, syncKeepingMarks())
        assertEquals(totalRows() - 1, marked().size)
        assertTrue(marked().isNotEmpty())
        box.hook = {}
        assertEquals(SyncResult.Ok(125), syncKeepingMarks())
    }

    @Test fun firstFetchIsSilent() {
        fill("INBOX", 3)
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun olderIsSilent() {
        box.add("INBOX", NOW - 1 * DAY)
        repeat(5) { box.add("INBOX", NOW - 100 * DAY - it * SECOND) }
        sync()
        assertEquals(OlderResult.LOADED, older())
        assertEquals(6, totalRows())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun reloadIsSilent() {
        fill("INBOX", 3)
        sync()
        now += HOUR
        box.expire()
        box.add("INBOX", now - 10 * MINUTE, id = "fresh")
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertTrue("fresh" in remoteIds("INBOX"))
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun markedThenReadElsewhere() {
        box.add("INBOX", NOW - 1 * DAY)
        sync()
        now += HOUR
        val id = box.add("INBOX", now - 10 * MINUTE)
        syncKeepingMarks()
        assertEquals(1, marked().size)
        now += HOUR
        box.markRead(id, true)
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun coreAsksOnlyTheInbox() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 2 * DAY)
        sync()
        box.add("PROJ", NOW - 1 * HOUR)
        box.deltaCalls.clear()
        syncCore()
        assertEquals(listOf("INBOX"), box.deltaCalls.map { it.first })
        assertEquals(1, remoteIds("PROJ").size)
    }

    @Test fun coreGoesOnWithAnUnfinishedFolder() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 2 * DAY)
        syncCore()
        assertEquals(1, remoteIds("PROJ").size)
    }

    @Test fun allAfterCoreCatchesUp() {
        box.folder("PROJ", "Project")
        box.add("INBOX", NOW - 1 * DAY)
        box.add("PROJ", NOW - 2 * DAY)
        sync()
        box.add("PROJ", NOW - 1 * HOUR)
        syncCore()
        assertEquals(1, remoteIds("PROJ").size)
        sync()
        assertEquals(2, remoteIds("PROJ").size)
    }

    /** What the fetch log would say about a run that [prepare] sets up: the cause the run left in its sink. */
    private fun causeOf(prepare: () -> Unit): Pair<SyncResult, String?> {
        prepare()
        val sink = TroubleSink()
        val result = runBlocking(sink) { syncer.sync("a") }
        return result to sink.cause
    }

    @Test fun aRefusedInboxNamesItsStatus() {
        box.add("INBOX", NOW - DAY)
        val (result, cause) = causeOf { box.hook = { if (it == "delta:INBOX") throw GraphRefusedException(403) } }
        assertEquals(SyncResult.Failed, result)
        assertEquals("inbox-graph-refused-403", cause)
    }

    @Test fun aRefusedInboxNamesGraphsErrorCode() {
        box.add("INBOX", NOW - DAY)
        val (_, cause) = causeOf { box.hook = { if (it == "delta:INBOX") throw GraphRefusedException(400, "ErrorInvalidRequest", "attachments") } }
        assertEquals("inbox-graph-refused-400-attachments-errorinvalidrequest", cause)
    }

    @Test fun aDeadTokenAndABusyServerAreToldApart() {
        assertEquals("graph-unreachable", causeOf { tokens.result = TokenResult.Offline }.second)
        tokens.result = TokenResult.Ok("token")
        box.add("INBOX", NOW - DAY)
        val busy = causeOf { box.hook = { if (it == "delta:INBOX") throw GraphBusyException(30) } }
        assertEquals(SyncResult.RetryLater(NOW + 30 * SECOND), busy.first)
        assertEquals("inbox-graph-busy", busy.second)
    }

    @Test fun aRefusedLoginNamesItself() {
        box.add("INBOX", NOW - DAY)
        val (result, cause) = causeOf { box.hook = { if (it == "delta:INBOX") throw GraphLoginException() } }
        assertEquals(SyncResult.NeedsLogin, result)
        assertEquals("inbox-graph-login", cause)
    }

    @Test fun aGoodRunLeavesNoCause() {
        box.add("INBOX", NOW - DAY)
        val (result, cause) = causeOf {}
        assertTrue(result is SyncResult.Ok)
        assertEquals(null, cause)
    }
}
