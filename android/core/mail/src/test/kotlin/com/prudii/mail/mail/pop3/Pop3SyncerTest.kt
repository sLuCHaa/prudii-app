package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MailSecurity

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.data.db.Pop3State as RowState
import com.prudii.mail.mail.net.ConnectionTrouble
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val START = 1_800_000_000_000L
private const val MINUTE = 60_000L
private const val SLACK = 5_000L
private const val MIB = 1024L * 1024

private class SyncerDiskStore(db: AppDatabase) : MailStore(db) {
    var full = false
    override suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean): List<Long> {
        if (full) throw SQLiteFullException("full")
        return super.putPage(folder, mails, announce)
    }
}

private class Msg(var uidl: String, val raw: String)

private class MemoryStates : Pop3StateStore {
    private val map = HashMap<String, Pop3State>()
    override suspend fun load(accountId: String) = map[accountId] ?: Pop3State()
    override suspend fun save(accountId: String, state: Pop3State) { map[accountId] = state }
    override suspend fun forget(accountId: String) { map.remove(accountId) }
}

@RunWith(RobolectricTestRunner::class)
class Pop3SyncerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var mails: SyncerDiskStore
    private lateinit var pop3: Pop3Store
    private lateinit var syncer: Pop3Syncer
    private val config = Pop3Config("localhost", 995, MailSecurity.TLS, "user", "secret")
    private val server = mutableListOf<Msg>()
    private val events = mutableListOf<String>()
    private val troubles = mutableListOf<ConnectionTrouble>()
    private val retrieved = mutableListOf<Int>()
    private var tops = 0
    private var connections = 0
    private var stopped: Pop3Listing? = null
    private var loginDelay: Int? = null
    private var failAfter = Int.MAX_VALUE
    private var noTop = false
    private var topFailAfter = Int.MAX_VALUE
    private val lying = HashSet<Int>()
    private val refused = HashSet<Int>()
    private var topCost = 0L
    private val bigSizes = HashMap<Int, Long>()
    private var now = START

    private val client = object : Pop3Client {
        override suspend fun list(config: Pop3Config): Pop3Listing = throw UnsupportedOperationException()

        override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> {
            connections++
            stopped?.let { return Pop3Outcome.Stopped(it) }
            return Pop3Outcome.Done(work(FakeSession(server.toList())))
        }
    }

    private inner class FakeSession(private val msgs: List<Msg>) : Pop3Session {
        override val items = msgs.mapIndexed { i, m -> Pop3Item(i + 1, m.uidl) }
        override val loginDelaySeconds get() = loginDelay
        override suspend fun sizes() = msgs.mapIndexed { i, m -> (i + 1) to (bigSizes[i + 1] ?: m.raw.length.toLong()) }.toMap()

        override suspend fun headers(number: Int): ByteArray? {
            if (noTop) return null
            if (tops >= topFailAfter) throw Pop3UnavailableException("cut", ConnectionTrouble.SERVER)
            tops++
            now += topCost
            return (msgs[number - 1].raw.substringBefore("\r\n\r\n") + "\r\n\r\n").toByteArray()
        }

        override suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean {
            if (retrieved.size >= failAfter) throw Pop3UnavailableException("cut", ConnectionTrouble.SERVER)
            if (number in refused) throw Pop3UnavailableException("retrieve refused", ConnectionTrouble.SERVER)
            retrieved += number
            val bytes = msgs[number - 1].raw.toByteArray()
            into.write(bytes)
            // The server said less than it sent: the limit is hit although LIST was below it.
            return number !in lying
        }

        override suspend fun delete(number: Int) = throw UnsupportedOperationException()
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("pop3-syncer.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "pop3-syncer.db").allowMainThreadQueries().build()
        mails = SyncerDiskStore(db)
        pop3 = Pop3Store(db, mails, Pop3Files(tmp.newFolder("pop3")), { now })
        syncer = Pop3Syncer(client, { if (it == "a") config else null }, MemoryStates(), pop3, { Pop3Rule() }, db, { _, e -> events += e }, { now }, { troubles += it })
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0)) }
    }

    @After fun tearDown() { db.close() }

    private fun raw(id: String?, body: String = "body $id", date: String = "Mon, 01 Jan 2024 10:00:00 +0000") = buildString {
        if (id != null) append("Message-ID: <$id@example.test>\r\n")
        append("Date: $date\r\nFrom: f <f@example.test>\r\nSubject: s $id\r\n\r\n$body")
    }

    private fun add(count: Int, from: Int = server.size + 1) {
        for (i in from until from + count) server += Msg("u$i", raw("m$i"))
    }

    private fun newUidls(prefix: String) { server.forEachIndexed { i, m -> m.uidl = "$prefix$i" } }

    /** A fetch as the account syncer ends it: what was reported is announced. */
    private fun sync() = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) mails.announced(mails.unannounced("a")) } }
    private fun syncKeepingMarks() = runBlocking { syncer.sync("a") }
    private fun marked() = runBlocking { mails.unannounced("a") }
    private fun older() = runBlocking { syncer.loadOlder("a", folder(FolderRole.INBOX).id) }
    private fun folder(role: FolderRole) = runBlocking { pop3.folders("a").getValue(role) }
    private fun mailCount() = runBlocking { db.accountDao().mailCount("a") }
    private fun rows() = runBlocking { db.pop3MailDao().forAccount("a") }
    private fun count(state: RowState) = rows().count { it.state == state }
    private fun ids() = rows().mapNotNull { it.messageId }

    @Test fun firstRunNewest200() {
        add(5000)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(200, mailCount())
        assertEquals((5000 downTo 4801).toList(), retrieved)
        assertEquals((4801..5000).map { "<m$it@example.test>" }.toSet(), ids().toSet())
        assertEquals(200, count(RowState.STORED))
        assertEquals(4800, count(RowState.OLDER))
        assertTrue(rows().all { it.quiet })
    }

    @Test fun progressAndTimes() {
        add(250)
        sync()
        val inbox = folder(FolderRole.INBOX)
        assertEquals(1L, inbox.syncedUpTo)
        assertEquals(0L, inbox.backfillTo)
        assertEquals(Int.MAX_VALUE, inbox.serverMessages)
        for (role in listOf(FolderRole.INBOX, FolderRole.ARCHIVE, FolderRole.TRASH)) assertEquals(now, folder(role).syncedAt)
        now += MINUTE
        assertEquals(OlderResult.LOADED, older())
        assertEquals(0, folder(FolderRole.INBOX).serverMessages)
        for (role in listOf(FolderRole.INBOX, FolderRole.ARCHIVE, FolderRole.TRASH)) assertEquals(now, folder(role).syncedAt)
    }

    @Test fun loadOlder() {
        add(5000)
        sync()
        for (total in listOf(400, 600, 800)) {
            assertEquals(OlderResult.LOADED, older())
            assertEquals(total, mailCount())
        }
        assertTrue(rows().all { it.quiet })
    }

    @Test fun loadOlderUntilNoneLeft() {
        add(250)
        sync()
        assertEquals(OlderResult.LOADED, older())
        assertEquals(250, mailCount())
        assertEquals(OlderResult.NONE_LEFT, older())
        assertEquals(250, mailCount())
    }

    @Test fun abortAndResume() {
        add(200)
        failAfter = 80
        assertEquals(SyncResult.Failed, sync())
        assertEquals(80, mailCount())
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
        failAfter = Int.MAX_VALUE
        add(1)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(201, mailCount())
        // Every number came once over the two runs: nothing was fetched twice.
        assertEquals(201, retrieved.size)
        assertEquals(201, retrieved.toSet().size)
        assertEquals(201, ids().toSet().size)
        assertEquals(201, count(RowState.STORED))
    }

    @Test fun refusedMailDoesNotBlockOlderOnes() {
        add(5)
        refused += 5
        assertEquals(SyncResult.Failed, sync())
        assertEquals(0, mailCount())
        // The failed mail now waits at the end: the older four come first.
        assertEquals(SyncResult.Failed, sync())
        assertEquals(4, mailCount())
        assertEquals(1, count(RowState.OPEN))
        // It stays tryable: once the server gives it, nothing is lost.
        refused.clear()
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(5, mailCount())
        assertEquals(5, count(RowState.STORED))
    }

    @Test fun rematchKeepsItsProgressAcrossRuns() {
        add(30)
        sync()
        newUidls("n")
        topCost = 10_000
        tops = 0
        assertEquals(SyncResult.Ok(0), sync())
        // The time budget of one run ends the matching early; what was found is saved.
        assertTrue(tops in 1..10)
        val after = tops
        assertTrue(rows().any { it.uidl?.startsWith("n") == true })
        var runs = 1
        while (runs < 20 && rows().any { it.uidl?.startsWith("n") != true }) { sync(); runs++ }
        assertTrue(runs > 1)
        assertEquals(30, mailCount())
        assertEquals(30, count(RowState.STORED))
        assertEquals(30, rows().count { it.matched })
        assertTrue(rows().all { it.uidl!!.startsWith("n") })
        assertEquals(listOf("uidl-reset"), events)
        // Every server mail was looked at once: no work was repeated.
        assertEquals(30, tops - 0)
        assertTrue(after < 30)
    }

    @Test fun newMailsCount() {
        add(5)
        assertEquals(SyncResult.Ok(0), sync())
        add(3)
        assertEquals(SyncResult.Ok(3), sync())
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(8, mailCount())
    }

    @Test fun goneOnServer() {
        add(3)
        sync()
        val archive = folder(FolderRole.ARCHIVE)
        val mail = runBlocking { db.mailDao().byRemote(folder(FolderRole.INBOX).id, rows().first().source!!.removeSuffix(".eml")) }!!
        runBlocking { db.mailDao().moveTo(mail.id, archive.id, mail.remoteId!!, null) }
        server.clear()
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(3, mailCount())
        assertEquals(mail.id, runBlocking { db.mailDao().byId(mail.id) }!!.id)
        assertEquals(archive.id, runBlocking { db.mailDao().byId(mail.id) }!!.folderId)
        assertEquals(3, count(RowState.STORED))
    }

    @Test fun allUidlsNew() {
        add(500)
        sync()
        val inbox = folder(FolderRole.INBOX)
        val archive = folder(FolderRole.ARCHIVE)
        val first = runBlocking { rows().first { it.state == RowState.STORED } }
        val mail = runBlocking { db.mailDao().byId(first.mailId!!) }!!
        runBlocking {
            db.mailDao().moveTo(mail.id, archive.id, mail.remoteId!!, null)
            db.mailDao().setFlags(mail.id, false, true)
            db.accountDao().insertOp(
                PendingOpEntity(
                    accountId = "a", mailId = mail.id, type = OpType.READ, value = true, targetFolderId = null, revision = 1, started = false,
                    attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
                ),
            )
        }
        val before = runBlocking { db.mailDao().byId(mail.id) }!!
        retrieved.clear()
        newUidls("n")
        add(1)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(201, mailCount())
        assertEquals(listOf(501), retrieved)
        assertEquals(201, count(RowState.STORED))
        assertEquals(300, count(RowState.OLDER))
        assertEquals(200, rows().count { it.matched })
        assertTrue(rows().none { it.state == RowState.OPEN })
        assertEquals(listOf("uidl-reset"), events)
        val after = runBlocking { db.mailDao().byId(mail.id) }!!
        assertEquals(before, after)
        assertTrue(after.starred)
        assertEquals(1, runBlocking { db.pendingOpDao().waitingCount("a") })
        assertEquals(inbox.id, folder(FolderRole.INBOX).id)
        retrieved.clear()
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(emptyList<Int>(), retrieved)
        assertEquals(201, mailCount())
    }

    @Test fun allUidlsNewKeepsDeleted() {
        add(6)
        sync()
        val row = rows().first()
        runBlocking {
            pop3Remove(row.mailId!!)
            db.pop3MailDao().update(row.copy(state = RowState.DELETED, mailId = null))
        }
        retrieved.clear()
        newUidls("n")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(5, mailCount())
        assertEquals(emptyList<Int>(), retrieved)
        val kept = runBlocking { db.pop3MailDao().forAccount("a") }.single { it.id == row.id }
        assertEquals(RowState.DELETED, kept.state)
        assertTrue(kept.matched)
        assertEquals(6, rows().size)
    }

    private suspend fun pop3Remove(mailId: Long) = MailStore(db).removeMail(mailId)

    @Test fun sameMessageId() {
        server += Msg("a", raw("same", "one"))
        server += Msg("b", raw("same", "two"))
        server += Msg("c", raw("other"))
        add(3, 100)
        sync()
        assertEquals(6, mailCount())
        newUidls("n")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(6, mailCount())
        assertEquals(6, rows().count { it.matched })
        assertEquals(6, count(RowState.STORED))
        // Each one found its twin: the same mail rows are still tied to the same sources.
        assertEquals(6, rows().mapNotNull { it.mailId }.toSet().size)
        // Swapped order on the server: the sources decide, not the position.
        server.reverse()
        newUidls("v")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(6, mailCount())
        assertEquals(6, rows().mapNotNull { it.mailId }.toSet().size)
    }

    @Test fun noMessageId() {
        server += Msg("a", raw(null, "one"))
        server += Msg("b", raw(null, "two"))
        add(3, 100)
        sync()
        val sources = rows().filter { it.messageId == null }.associate { it.sha256!! to it.mailId!! }
        server.reverse()
        newUidls("n")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(5, mailCount())
        assertEquals(sources, rows().filter { it.messageId == null }.associate { it.sha256!! to it.mailId!! })
        assertTrue(rows().all { it.matched })
        // A mail with the same date but other bytes is new.
        server += Msg("z", raw(null, "three"))
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(6, mailCount())
    }

    @Test fun withoutTopTheSourceIsUsed() {
        add(6)
        sync()
        noTop = true
        retrieved.clear()
        newUidls("n")
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(6, mailCount())
        assertEquals(6, retrieved.size)
        assertEquals(6, rows().count { it.matched })
        assertEquals(0, tops)
    }

    @Test fun tooLargeMail() {
        add(3)
        bigSizes[2] = 101 * MIB
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf(3, 1), retrieved)
        assertEquals(3, mailCount())
        assertEquals(1, count(RowState.TOO_LARGE))
        assertEquals(2, count(RowState.STORED))
        val row = rows().single { it.state == RowState.TOO_LARGE }
        assertEquals("u2", row.uidl)
        val mail = runBlocking { db.mailDao().byId(row.mailId!!) }!!
        assertEquals("s m2", mail.subject)
        // It stays as it is and holds nothing up.
        add(1)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(listOf(3, 1, 4), retrieved)
    }

    @Test fun inUse() {
        stopped = Pop3Listing.InUse
        assertEquals(SyncResult.RetryLater(now + 10 * MINUTE), sync())
        now += 10 * MINUTE
        stopped = Pop3Listing.TooSoon
        assertEquals(SyncResult.RetryLater(now + 20 * MINUTE), sync())
        assertEquals(2, connections)
    }

    @Test fun loginDelay() {
        add(250)
        loginDelay = 900
        assertEquals(SyncResult.Ok(0), sync())
        val earliest = now + 15 * MINUTE - SLACK
        now = earliest - 1
        assertEquals(SyncResult.RetryLater(earliest), sync())
        assertEquals(OlderResult.FAILED, older())
        assertEquals(1, connections)
        now = earliest
        assertEquals(OlderResult.LOADED, older())
        assertEquals(2, connections)
    }

    @Test fun badPassword() {
        add(250)
        sync()
        stopped = Pop3Listing.NeedsLogin()
        assertEquals(SyncResult.NeedsLogin, sync())
        assertEquals(OlderResult.NEEDS_LOGIN, older())
    }

    @Test fun fullDisk() {
        add(5)
        mails.full = true
        assertEquals(SyncResult.Failed, sync())
        assertEquals(0, mailCount())
        assertEquals(5, count(RowState.OPEN))
        assertTrue(troubles.isEmpty())
        mails.full = false
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(5, mailCount())
        assertEquals(5, count(RowState.STORED))
        assertEquals(5, rows().size)
        assertFalse(rows().any { it.source == null })
    }

    @Test fun abortWhileMatching() {
        add(10)
        sync()
        newUidls("n")
        topFailAfter = 4
        assertEquals(SyncResult.Failed, sync())
        // What was found before the line broke is kept; the next run only looks for the others.
        assertEquals(4, rows().count { it.matched })
        topFailAfter = Int.MAX_VALUE
        add(1)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(11, mailCount())
        assertEquals(11, count(RowState.STORED))
        assertEquals(10, rows().count { it.matched })
    }

    @Test fun duplicateUidlOnServer() {
        add(3)
        server += Msg("u2", raw("again"))
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(3, mailCount())
        assertEquals(3, rows().size)
        add(1, 10)
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(4, mailCount())
    }

    @Test fun fewUidlsAreNewMails() {
        add(3)
        sync()
        newUidls("n")
        // Below five mails on both sides the probe's rule says: removed elsewhere, new ones arrived.
        assertEquals(SyncResult.Ok(3), sync())
        assertEquals(6, mailCount())
        assertEquals(emptyList<String>(), events)
    }

    @Test fun forgottenServerIsQuietAndCapped() {
        add(3)
        sync()
        runBlocking { pop3.forgetServer("a") }
        server.clear()
        add(300, 100)
        // Another mailbox: below five stored mails still a reset; first-fetch rules apply.
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(203, count(RowState.STORED))
        assertEquals(100, count(RowState.OLDER))
        assertTrue(rows().filter { it.uidl != null && it.uidl!!.startsWith("u") && it.messageId != null }.all { it.quiet })
        // The mark is spent: a later mail is a normal new mail.
        add(1, 1000)
        assertEquals(SyncResult.Ok(1), sync())
    }

    @Test fun forgottenServerSameMailboxNoDuplicates() {
        add(3)
        sync()
        runBlocking { pop3.forgetServer("a") }
        newUidls("n")
        add(10, 100)
        sync()
        assertEquals(13, mailCount())
        assertEquals(13, ids().toSet().size)
    }

    @Test fun countSurvivesAFailedRun() {
        add(2)
        assertEquals(SyncResult.Ok(0), sync())
        add(3)
        failAfter = retrieved.size + 2
        assertEquals(SyncResult.Failed, sync())
        failAfter = Int.MAX_VALUE
        assertEquals(SyncResult.Ok(3), sync())
        assertEquals(SyncResult.Ok(0), sync())
    }

    @Test fun loadOlderKeepsTheCount() {
        add(250)
        assertEquals(SyncResult.Ok(0), sync())
        add(1)
        assertEquals(OlderResult.LOADED, older())
        assertEquals(SyncResult.Ok(1), sync())
    }

    @Test fun backoffFollowsTheInterval() {
        val slow = Pop3Syncer(client, { config }, MemoryStates(), pop3, { Pop3Rule() }, db, { _, _ -> }, { now }, { }, { 15 })
        stopped = Pop3Listing.InUse
        assertEquals(SyncResult.RetryLater(now + 30 * MINUTE), runBlocking { slow.sync("a") })
    }

    @Test fun sizeLiesAboutTheLimit() {
        add(3)
        lying += 2
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(RowState.TOO_LARGE, rows().single { it.uidl == "u2" }.state)
        assertEquals(RowState.STORED, rows().single { it.uidl == "u3" }.state)
        // The session is over: the mail below it waits for the next run.
        assertEquals(RowState.OPEN, rows().single { it.uidl == "u1" }.state)
        val mail = runBlocking { db.mailDao().byId(rows().single { it.uidl == "u2" }.mailId!!) }!!
        assertEquals("s m2", mail.subject)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(RowState.STORED, rows().single { it.uidl == "u1" }.state)
        assertEquals(1, count(RowState.TOO_LARGE))
    }

    @Test fun markedForAllKinds() {
        add(1)
        sync()
        add(2)
        assertEquals(SyncResult.Ok(2), syncKeepingMarks())
        assertEquals(2, marked().size)
        assertEquals(listOf("<m2@example.test>", "<m3@example.test>"), marked().map { id -> runBlocking { db.mailDao().byId(id)!!.messageId!! } }.sorted())
    }

    @Test fun abortKeepsMarks() {
        add(1)
        sync()
        add(3)
        failAfter = 3
        assertEquals(SyncResult.Failed, syncKeepingMarks())
        assertEquals(2, marked().size)
        failAfter = Int.MAX_VALUE
        // The third mail comes with the next run; the first two are reported once, with it.
        assertEquals(SyncResult.Ok(3), syncKeepingMarks())
        runBlocking { mails.announced(marked()) }
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
    }

    @Test fun firstFetchIsSilent() {
        add(5)
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun olderIsSilent() {
        add(250)
        sync()
        assertEquals(OlderResult.LOADED, older())
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun reloadIsSilent() {
        add(30)
        sync()
        newUidls("n")
        assertEquals(SyncResult.Ok(0), syncKeepingMarks())
        assertEquals(30, mailCount())
        assertEquals(emptyList<Long>(), marked())
    }
}
