package com.prudii.mail.mail.imap

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.mail.net.ConnectionTrouble
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TreeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L
private val TODAY = LocalDate.ofInstant(Instant.ofEpochMilli(NOW), ZoneOffset.UTC)

/** A server that lives in memory: it knows UIDs, days of age and flags, nothing else. */
private class FakeServer {
    class Entry(
        val uid: Long, val day: LocalDate, var read: Boolean, var starred: Boolean, val messageId: String?,
        /** The change number of the last change of this entry (CONDSTORE). */
        var modSeq: Long = 0, var deleted: Boolean = false,
    )
    class Box(var uidValidity: Long = 1, var next: Long = 1, val entries: TreeMap<Long, Entry> = TreeMap(), var role: FolderRole? = null, var modSeq: Long = 100)

    /** The server knows CONDSTORE. Off: old tests walk the old way. */
    var condstore = false

    val boxes = linkedMapOf<String, Box>()
    var gmail = false
    val mailCalls = mutableListOf<List<Long>>()
    val log = mutableListOf<String>()
    val statusPaths = mutableListOf<String>()
    var hook: (String) -> Unit = {}

    fun box(path: String) = boxes.getOrPut(path) { Box() }

    fun add(path: String, daysOld: Int, read: Boolean = false, messageId: String? = null): Long {
        val b = box(path)
        val uid = b.next++
        b.entries[uid] = Entry(uid, TODAY.minusDays(daysOld.toLong()), read, false, messageId ?: "<m$uid@$path>", modSeq = ++b.modSeq)
        return uid
    }

    fun setRead(path: String, uid: Long, read: Boolean) = box(path).let { b -> b.entries.getValue(uid).let { it.read = read; it.modSeq = ++b.modSeq } }

    fun markDeleted(path: String, uid: Long) = box(path).let { b -> b.entries.getValue(uid).let { it.deleted = true; it.modSeq = ++b.modSeq } }

    /** Gone for good; the change number does not move. */
    fun expunge(path: String, uid: Long) { box(path).entries.remove(uid) }

    /** The server renumbers: new validity, every mail gets a UID from [first] up. */
    fun renumber(path: String, validity: Long, first: Long) {
        val b = box(path)
        val old = b.entries.values.toList()
        b.entries.clear()
        old.forEachIndexed { i, e -> b.entries[first + i] = Entry(first + i, e.day, e.read, e.starred, e.messageId, modSeq = ++b.modSeq) }
        b.uidValidity = validity
        b.next = first + old.size
    }

    fun mail(e: Entry) = NewMail(
        remoteId = e.uid.toString(), messageId = e.messageId, gmailId = null, subject = "subject ${e.uid}", fromName = "from",
        fromAddress = "from@example.test", recipients = "to@example.test",
        receivedAt = e.day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(), flags = MailFlags(e.read, e.starred),
        attachments = emptyList(), text = "text ${e.uid}", html = null,
    )
}

private class FakeMailbox(val server: FakeServer) : ImapMailbox {
    private var current = ""
    private val box get() = server.box(current)
    override val isGmail get() = server.gmail
    private fun call(name: String) { server.log += name; server.hook(name) }

    override suspend fun folders(): List<RemoteFolder> {
        call("folders")
        return server.boxes.map { (path, b) ->
            RemoteFolder(path, path, b.role ?: if (path == "INBOX") FolderRole.INBOX else FolderRole.CUSTOM, true)
        }
    }
    private fun state(path: String) = server.box(path).let { FolderState(it.uidValidity, it.next, it.entries.size, if (server.condstore) it.modSeq else null) }
    override suspend fun status(path: String): FolderState { call("status"); server.statusPaths += path; return state(path) }
    override suspend fun open(path: String, writable: Boolean): FolderState { call("open"); current = path; return state(path) }
    override suspend fun uidsSince(day: LocalDate): List<Long> { call("since"); return box.entries.values.filter { it.day >= day }.map { it.uid } }
    override suspend fun uidsAbove(uid: Long): List<Long> { call("above"); return box.entries.keys.filter { it > uid } }
    override suspend fun uidsBelow(uid: Long): List<Long> { call("below"); return box.entries.keys.filter { it < uid } }
    override suspend fun uidsByMessageId(messageId: String): List<Long> {
        call("byId")
        return box.entries.values.filter { it.messageId == messageId }.map { it.uid }
    }
    override suspend fun flags(fromUid: Long, toUid: Long): Map<Long, MailFlags> {
        call("flags")
        return box.entries.subMap(fromUid, true, toUid, true).filterValues { !it.deleted }.mapValues { MailFlags(it.value.read, it.value.starred) }
    }
    override suspend fun changedFlags(fromUid: Long, toUid: Long, since: Long): Map<Long, MailFlags?> {
        call("changed")
        return box.entries.subMap(fromUid, true, toUid, true).filterValues { it.modSeq > since }
            .mapValues { if (it.value.deleted) null else MailFlags(it.value.read, it.value.starred) }
    }
    override suspend fun uidsBetween(fromUid: Long, toUid: Long): Set<Long> {
        call("between")
        return box.entries.subMap(fromUid, true, toUid, true).filterValues { !it.deleted }.keys.toSet()
    }
    override suspend fun setFlag(uid: Long, flag: MailFlag, on: Boolean) = TODO()
    override suspend fun move(uid: Long, targetPath: String) = TODO()
    override suspend fun expunge(uid: Long) = TODO()
    override suspend fun mails(uids: List<Long>): List<NewMail> {
        server.mailCalls += uids
        call("mails")
        return uids.mapNotNull { box.entries[it] }.map { server.mail(it) }
    }
}

private class FakeClient(val server: FakeServer) : ImapClient {
    override suspend fun inboxState(config: ImapConfig): FolderState = TODO()
    override fun idle(config: ImapConfig, refreshMillis: () -> Long, renew: kotlinx.coroutines.flow.Flow<Unit>): kotlinx.coroutines.flow.Flow<IdleEvent> = TODO()
    override suspend fun <T> mailbox(config: ImapConfig, work: suspend ImapMailbox.() -> T): T = FakeMailbox(server).work()
}

private class FullDiskStore(db: AppDatabase) : MailStore(db) {
    var failAtPage = -1
    var pages = 0
    override suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean): List<Long> {
        pages++
        if (pages == failAtPage) throw SQLiteFullException("full")
        return super.putPage(folder, mails, announce)
    }
}

@RunWith(RobolectricTestRunner::class)
class ImapSyncerTest {
    private lateinit var db: AppDatabase
    private lateinit var store: FullDiskStore
    private val server = FakeServer()
    private var now = NOW
    private val troubles = mutableListOf<ConnectionTrouble>()
    private var config: ImapConfig? = ImapConfig("localhost", 993, "user", ImapAuth.Password("secret"))
    private lateinit var syncer: ImapSyncer
    private val steps = mutableListOf<FolderStep>()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("syncer.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "syncer.db").allowMainThreadQueries().build()
        store = FullDiskStore(db)
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.IMAP, "a", 0, 0)) }
        server.box("INBOX")
        syncer = ImapSyncer(FakeClient(server), ImapConfigLookup { config }, store, db, { now }, { troubles += it }, { steps += it })
    }

    @After fun tearDown() { db.close() }

    private fun folder(path: String = "INBOX") = runBlocking { db.folderDao().folders("a").first { it.path == path } }
    private fun uids(path: String = "INBOX") = runBlocking { db.mailDao().inRange(folder(path).id, 0, Long.MAX_VALUE).map { it.remoteId!!.toLong() }.sorted() }
    private fun older(path: String = "INBOX") = runBlocking { syncer.loadOlder("a", folder(path).id) }
    /** A fetch as the account syncer ends it: what was reported is announced. */
    private fun sync() = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }
    private fun syncCore() = runBlocking { syncer.sync("a", FetchScope.CORE).also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }
    private fun syncKeepingMarks() = runBlocking { syncer.sync("a") }
    private fun marked() = runBlocking { store.unannounced("a") }

    private fun addOp(mailId: Long, type: OpType) = runBlocking {
        db.accountDao().insertOp(
            PendingOpEntity(accountId = "a", mailId = mailId, type = type, value = true, targetFolderId = null, revision = 1, started = false,
                attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0),
        )
    }
    private fun mailId(path: String, uid: Long) = runBlocking { db.mailDao().byRemote(folder(path).id, uid.toString())!!.id }
    private fun ops(mailId: Long) = runBlocking { db.pendingOpDao().forMail(mailId) }

    /** An older mail the user has loaded by hand: stored without the 90 day window. */
    private fun loadByHand(uid: Long) = runBlocking {
        store.putPage(folder(), listOf(server.mail(server.box("INBOX").entries[uid]!!)))
    }

    private fun counted() = steps.map { it.loaded to it.total }

    private val hour = 60 * 60 * 1000L
    private fun threeOnTheServer() { server.condstore = true; repeat(3) { server.add("INBOX", 1) }; sync(); server.log.clear() }
    private fun asked() = server.log.filter { it in setOf("flags", "changed", "between") }

    @Test fun nothingChangedAsksForNoFlags() {
        threeOnTheServer()
        now += hour
        sync()
        assertEquals(emptyList<String>(), asked())
        assertEquals(103L, folder().highestModSeq)
    }

    @Test fun aChangedMarkArrives() {
        threeOnTheServer()
        server.setRead("INBOX", 2, true)
        sync()
        assertEquals(listOf("changed"), asked())
        assertTrue(runBlocking { db.mailDao().byRemote(folder().id, "2")!!.read })
        assertFalse(runBlocking { db.mailDao().byRemote(folder().id, "1")!!.read })
        assertEquals(104L, folder().highestModSeq)
    }

    @Test fun aRemovedMailGoes() {
        threeOnTheServer()
        server.expunge("INBOX", 2)
        sync()
        assertEquals(listOf("between"), asked())
        assertEquals(listOf(1L, 3L), uids())
    }

    @Test fun arrivalAndRemovalTogether() {
        threeOnTheServer()
        server.expunge("INBOX", 2)
        server.add("INBOX", 0)
        sync()
        // as many as before, and still the removed one goes
        assertEquals(listOf(1L, 3L, 4L), uids())
        assertTrue("between" in asked())
    }

    @Test fun markedDeletedGoes() {
        threeOnTheServer()
        server.markDeleted("INBOX", 2)
        sync()
        assertEquals(listOf("changed"), asked())
        assertEquals(listOf(1L, 3L), uids())
    }

    @Test fun onceADayEverythingIsCompared() {
        threeOnTheServer()
        now += 23 * hour
        sync()
        assertEquals(emptyList<String>(), asked())
        now += 2 * hour
        sync()
        assertEquals(listOf("flags"), asked())
        assertEquals(now, folder().flagsFullAt)
        // a clock set back: the last full round lies ahead, so it counts as unknown
        server.log.clear()
        now -= 5 * 24 * hour
        sync()
        assertEquals(listOf("flags"), asked())
    }

    @Test fun abortedRunKeepsTheOldNumber() {
        threeOnTheServer()
        server.setRead("INBOX", 2, true)
        server.hook = { if (it == "changed") throw ImapUnavailableException("cut") }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(103L, folder().highestModSeq)
        server.hook = {}
        sync()
        assertTrue(runBlocking { db.mailDao().byRemote(folder().id, "2")!!.read })
        assertEquals(104L, folder().highestModSeq)
    }

    @Test fun newUidValidityComparesEverything() {
        threeOnTheServer()
        server.renumber("INBOX", validity = 2, first = 50)
        sync()
        assertFalse("changed" in asked() || "between" in asked())
        assertEquals(now, folder().flagsFullAt)
        assertEquals(listOf(50L, 51L, 52L), uids())
        assertEquals(106L, folder().highestModSeq)
    }

    @Test fun withoutCondstoreAsToday() {
        repeat(3) { server.add("INBOX", 1) }
        sync()
        server.log.clear()
        sync()
        assertEquals(listOf("flags"), asked())
        assertNull(folder().highestModSeq)
        assertNull(folder().flagsFullAt)
    }

    @Test fun firstFetchReportsEachPackage() {
        repeat(250) { server.add("INBOX", 3) }
        sync()
        assertEquals(listOf(null to null, 0 to 250, 100 to 250, 200 to 250, 250 to 250), counted())
        assertTrue(steps.all { it.accountId == "a" && it.folderId == folder().id })
    }

    @Test fun resumeStartsWhereTheAbortStopped() {
        repeat(250) { server.add("INBOX", 3) }
        var calls = 0
        server.hook = { if (it == "mails" && ++calls == 2) throw ImapUnavailableException("cut") }
        assertEquals(SyncResult.Failed, sync())
        steps.clear()
        server.hook = {}
        sync()
        assertEquals(null to null, counted().first())
        assertEquals(100 to 250, counted().first { it.first != null })
        assertEquals(250 to 250, counted().last())
    }

    @Test fun finishedFolderGivesNoStep() {
        server.add("INBOX", 1)
        server.add("Other", 1)
        sync()
        steps.clear()
        server.add("INBOX", 0)
        sync()
        assertTrue(steps.isEmpty())
    }

    @Test fun mailThatArrivesDuringTheFetchIsNotCounted() {
        repeat(150) { server.add("INBOX", 3) }
        server.hook = { if (it == "since") server.add("INBOX", 0) }
        sync()
        assertEquals(listOf(null to null, 0 to 150, 100 to 150, 150 to 150), counted())
    }

    @Test fun firstRunLoads90Days() {
        val young = server.add("INBOX", 1)
        val edge = server.add("INBOX", 89)
        server.add("INBOX", 91)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf(young, edge), uids())
    }

    @Test fun hundredThousandMails() {
        repeat(99_700) { server.add("INBOX", 400) }
        repeat(300) { server.add("INBOX", 5) }
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(300, uids().size)
        assertEquals(3, server.mailCalls.size)
        assertEquals(listOf(100_000L, 99_901L), listOf(server.mailCalls[0].first(), server.mailCalls[0].last()))
        assertTrue(server.mailCalls[0].first() > server.mailCalls[1].first() && server.mailCalls[1].first() > server.mailCalls[2].first())
        assertEquals(100, server.mailCalls[2].size)
    }

    @Test fun abortAndResume() {
        repeat(500) { server.add("INBOX", 3) }
        var calls = 0
        server.hook = { if (it == "mails" && ++calls == 3) throw ImapUnavailableException("cut") }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(200, uids().size)
        server.add("INBOX", 0)
        server.hook = {}
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals((1L..501L).toList(), uids())
    }

    @Test fun newMailsCount() {
        server.add("INBOX", 1)
        server.box("Other")
        sync()
        server.add("INBOX", 0)
        server.add("INBOX", 0)
        server.add("INBOX", 0, read = true)
        assertEquals(SyncResult.Ok(2), sync())
        server.add("Other", 0)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(1, uids("Other").size)
    }

    @Test fun otherFolderIsSkippedWhenNothingChanged() {
        server.add("INBOX", 1)
        server.add("Other", 1)
        sync()
        server.log.clear()
        sync()
        assertEquals(1, server.log.count { it == "open" })
        assertEquals(1, server.log.count { it == "status" })
        now += 7 * 3_600_000L
        server.log.clear()
        sync()
        assertEquals(2, server.log.count { it == "open" })
    }

    @Test fun newUidValidity() {
        val inside = server.add("INBOX", 2, messageId = "<in@x>")
        val outsideA = server.add("INBOX", 200, messageId = "<out@x>")
        val outsideB = server.add("INBOX", 200, messageId = "<out@x>")
        sync()
        loadByHand(outsideA)
        loadByHand(outsideB)
        addOp(mailId("INBOX", inside), OpType.READ)
        addOp(mailId("INBOX", outsideA), OpType.MOVE)
        server.renumber("INBOX", validity = 2, first = 100)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(2L, folder().uidValidity)
        // inside the window: the action stays with the same mail
        val read = ops(mailId("INBOX", 100)).single()
        assertEquals(OpType.READ, read.type)
        assertEquals(OpState.WAITING, read.state)
        // outside: the server finds two, so the action fails and the row stays; the other row goes
        val rows = runBlocking { db.mailDao().detached(folder().id) }
        assertEquals(1, rows.size)
        val failed = ops(rows.single().id).single()
        assertEquals(OpState.FAILED, failed.state)
        assertEquals(OpReason.NOT_FOUND, failed.reason)
        assertEquals(OpType.MOVE, failed.type)
        // and again: still failed, nothing disappears
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(OpState.FAILED, ops(rows.single().id).single().state)
    }

    @Test fun newUidValidityFindsOneByMessageId() {
        server.add("INBOX", 2)
        val old = server.add("INBOX", 200, messageId = "<old@x>")
        sync()
        loadByHand(old)
        addOp(mailId("INBOX", old), OpType.READ)
        server.renumber("INBOX", validity = 5, first = 50)
        assertEquals(SyncResult.Ok(0), sync())
        val row = ops(mailId("INBOX", 51)).single()
        assertEquals(OpType.READ, row.type)
        assertEquals(OpState.WAITING, row.state)
        assertEquals(0, runBlocking { db.mailDao().detached(folder().id).size })
    }

    @Test fun knownMailsAreNotCountedAgain() {
        server.add("INBOX", 1)
        sync()
        val known = server.add("INBOX", 0)
        server.add("INBOX", 0)
        // the first one is already stored, as after a run that stopped before its cursor moved
        loadByHand(known)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(3, uids().size)
    }

    @Test fun deletedElsewhere() {
        val first = server.add("INBOX", 1)
        val second = server.add("INBOX", 1)
        sync()
        server.box("INBOX").entries.remove(first)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf(second), uids())
    }

    @Test fun readElsewhere() {
        val uid = server.add("INBOX", 1)
        sync()
        server.box("INBOX").entries[uid]!!.read = true
        server.box("INBOX").entries[uid]!!.starred = true
        sync()
        val row = runBlocking { db.mailDao().byRemote(folder().id, uid.toString())!! }
        assertTrue(row.read)
        assertTrue(row.starred)
    }

    @Test fun cutConnectionDeletesNothing() {
        repeat(3) { server.add("INBOX", 1) }
        sync()
        server.hook = { if (it == "flags") throw ImapUnavailableException("cut") }
        server.box("INBOX").entries.remove(1L)
        assertEquals(SyncResult.Failed, sync())
        assertEquals(listOf(1L, 2L, 3L), uids())
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
    }

    @Test fun fullDisk() {
        repeat(250) { server.add("INBOX", 1) }
        // page 1 writes the first cursors, pages 2 and 3 hold 200 mails, page 4 is the last 50
        store.failAtPage = 4
        assertEquals(SyncResult.Failed, sync())
        assertEquals(200, uids().size)
        assertEquals(51L, folder().backfillTo)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(250, uids().size)
        assertEquals(0L, folder().backfillTo)
    }

    @Test fun loadOlder() {
        repeat(450) { server.add("INBOX", 300) }
        server.add("INBOX", 1)
        sync()
        assertEquals(1, uids().size)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(201, uids().size)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(401, uids().size)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(451, uids().size)
        assertEquals(OlderResult.NONE_LEFT, older())
    }

    @Test fun loadOlderWithoutAnyMailInTheWindow() {
        repeat(250) { server.add("Projekt", 300) }
        sync()
        assertEquals(emptyList<Long>(), uids("Projekt"))
        server.mailCalls.clear()
        assertEquals(OlderResult.LOADED, older("Projekt"))
        assertEquals((51L..250L).toList(), uids("Projekt"))
        assertEquals(listOf((250L downTo 151L).toList(), (150L downTo 51L).toList()), server.mailCalls)
        assertEquals(0L, folder("Projekt").backfillTo)
        assertEquals(OlderResult.LOADED, older("Projekt"))
        assertEquals((1L..250L).toList(), uids("Projekt"))
        assertEquals(OlderResult.NONE_LEFT, older("Projekt"))
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals("a sync keeps them", 250, uids("Projekt").size)
    }

    @Test fun loadOlderLeavesNewMailsToTheSync() {
        server.add("INBOX", 300)
        sync()
        server.add("INBOX", 0)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(listOf(1L), uids())
        assertEquals("still counted as new", SyncResult.Ok(1), sync())
    }

    @Test fun loadOlderInAnEmptyFolder() {
        sync()
        assertEquals(OlderResult.NONE_LEFT, older())
    }

    @Test fun loadOlderInAnUnfinishedWindowMovesTheBookmark() {
        repeat(300) { server.add("INBOX", 3) }
        server.hook = { if (it == "mails") throw ImapUnavailableException("cut") }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(301L, folder().backfillTo)
        server.hook = {}
        assertEquals(OlderResult.LOADED, older())
        assertEquals(101L, folder().backfillTo)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(300, uids().size)
    }

    @Test fun failedLoadOlderIsNotTheEnd() {
        repeat(150) { server.add("INBOX", 300) }
        server.add("INBOX", 1)
        sync()
        server.hook = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        assertEquals(OlderResult.FAILED, older())
        assertEquals(listOf(ConnectionTrouble.UNREACHABLE), troubles)
        var calls = 0
        server.hook = { if (it == "mails" && ++calls == 2) throw ImapUnavailableException("cut") }
        assertEquals("cut in the middle", OlderResult.FAILED, older())
        assertEquals(101, uids().size)
        server.hook = {}
        store.failAtPage = store.pages + 1
        assertEquals("full disk", OlderResult.FAILED, older())
        config = null
        assertEquals("no password", OlderResult.FAILED, older())
        config = ImapConfig("localhost", 993, "user", ImapAuth.Password("secret"))
        server.box("INBOX").uidValidity = 2
        assertEquals("renumbered", OlderResult.FAILED, older())
    }

    @Test fun loadOlderBeforeTheFirstFetchIsNotTheEnd() {
        server.add("INBOX", 300)
        server.hook = { if (it == "open") throw ImapUnavailableException("cut") }
        sync()
        server.hook = {}
        assertEquals(OlderResult.FAILED, older())
    }

    @Test fun olderNeedsLogin() {
        server.add("INBOX", 300)
        sync()
        server.hook = { throw ImapLoginException() }
        assertEquals(OlderResult.NEEDS_LOGIN, older())
        assertTrue(troubles.isEmpty())
    }

    @Test fun olderMailsSurviveSync() {
        repeat(30) { server.add("INBOX", 300) }
        server.add("INBOX", 1)
        sync()
        runBlocking { syncer.loadOlder("a", folder().id) }
        assertEquals(31, uids().size)
        server.add("INBOX", 0)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(32, uids().size)
    }

    @Test fun loginRefusedNeedsLogin() {
        server.hook = { throw ImapLoginException() }
        assertEquals(SyncResult.NeedsLogin, sync())
        assertTrue(troubles.isEmpty())
    }

    @Test fun unavailableIsFailedAndReported() {
        server.hook = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        assertEquals(SyncResult.Failed, sync())
        assertEquals(listOf(ConnectionTrouble.UNREACHABLE), troubles)
    }

    @Test fun cancellationPassesThrough() {
        server.hook = { throw CancellationException("stop") }
        var passed = false
        runBlocking { try { syncer.sync("a") } catch (_: CancellationException) { passed = true } }
        assertTrue(passed)
    }

    @Test fun noConfigIsFailed() {
        config = null
        assertEquals(SyncResult.Failed, sync())
    }

    @Test fun gmailCopiesAreOnlyLoadedWhenOpened() {
        server.gmail = true
        server.add("INBOX", 1)
        server.add("All", 1)
        server.box("All").role = FolderRole.ALL
        sync()
        assertEquals(1, server.log.count { it == "open" })
        assertEquals(0, uids("All").size)
        assertEquals(SyncResult.Ok(0), runBlocking { syncer.syncFolder("a", folder("All").id) })
        assertEquals(1, uids("All").size)
    }

    @Test fun markedForAllKinds() {
        server.add("INBOX", 1)
        sync()
        val one = server.add("INBOX", 0)
        val two = server.add("INBOX", 0)
        server.add("INBOX", 0, read = true)
        assertEquals(SyncResult.Ok(2), syncKeepingMarks())
        assertEquals(setOf(one, two), marked().map { runBlocking { db.mailDao().byId(it)!!.remoteId!!.toLong() } }.toSet())
        assertEquals(2, marked().size)
    }

    @Test fun abortKeepsMarks() {
        server.add("INBOX", 1)
        sync()
        repeat(100) { server.add("INBOX", 0) }
        // The page is stored; the run breaks off afterwards, before it ends.
        server.hook = { if (it == "flags") throw ImapUnavailableException("cut") }
        assertEquals(SyncResult.Failed, syncKeepingMarks())
        assertEquals(100, marked().size)
        server.hook = {}
        // Nothing new now, and the mails of the broken run are reported once.
        assertEquals(SyncResult.Ok(100), syncKeepingMarks())
        assertEquals(100, marked().size)
        runBlocking { store.announced(marked()) }
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
    }

    @Test fun firstFetchIsSilent() {
        repeat(3) { server.add("INBOX", 1) }
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun olderIsSilent() {
        server.add("INBOX", 200)
        server.add("INBOX", 1)
        sync()
        assertEquals(1, uids().size)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(2, uids().size)
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun reloadIsSilent() {
        repeat(2) { server.add("INBOX", 2) }
        sync()
        server.renumber("INBOX", validity = 2, first = 100)
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun markedThenReadElsewhere() {
        server.add("INBOX", 1)
        sync()
        val uid = server.add("INBOX", 0)
        syncKeepingMarks()
        assertEquals(1, marked().size)
        server.box("INBOX").entries[uid]!!.read = true
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun coreAsksOnlyInboxAndSpam() {
        server.add("INBOX", 1)
        server.add("Other", 1)
        server.box("Spam").role = FolderRole.SPAM
        sync()
        server.add("Other", 0)
        server.statusPaths.clear()
        syncCore()
        assertTrue("Other" !in server.statusPaths)
        assertEquals(listOf(1L), uids("Other"))
    }

    @Test fun coreGoesOnWithAnUnfinishedFolder() {
        server.add("INBOX", 1)
        server.add("Other", 1)
        syncCore()
        assertEquals(listOf(1L), uids("Other"))
    }

    @Test fun allAfterCoreCatchesUp() {
        server.add("INBOX", 1)
        server.add("Other", 1)
        sync()
        server.add("Other", 0)
        syncCore()
        assertEquals(listOf(1L), uids("Other"))
        sync()
        assertEquals(listOf(1L, 2L), uids("Other"))
    }

    @Test fun spamIsStillAskedForItsStatusFirst() {
        server.add("INBOX", 1)
        server.box("Spam").role = FolderRole.SPAM
        server.add("Spam", 1)
        sync()
        server.add("Spam", 0)
        server.statusPaths.clear()
        syncCore()
        assertTrue("Spam" in server.statusPaths)
        assertEquals(listOf(1L, 2L), uids("Spam"))
    }
}
