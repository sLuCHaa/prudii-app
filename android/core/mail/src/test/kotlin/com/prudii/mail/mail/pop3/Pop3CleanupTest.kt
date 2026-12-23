package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MailSecurity

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State as RowState
import com.prudii.mail.mail.RemoteMailRef
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val START = 1_800_000_000_000L
private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR
private const val MIB = 1024L * 1024

private class CleanupDiskStore(db: AppDatabase) : MailStore(db) {
    var full = false
    override suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean): List<Long> {
        if (full) throw SQLiteFullException("full")
        return super.putPage(folder, mails, announce)
    }
}

private class CMsg(var uidl: String, val raw: String)

private class CleanupStates : Pop3StateStore {
    private val map = HashMap<String, Pop3State>()
    override suspend fun load(accountId: String) = map[accountId] ?: Pop3State()
    override suspend fun save(accountId: String, state: Pop3State) { map[accountId] = state }
    override suspend fun forget(accountId: String) { map.remove(accountId) }
}

@RunWith(RobolectricTestRunner::class)
class Pop3CleanupTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var mails: CleanupDiskStore
    private lateinit var files: Pop3Files
    private lateinit var pop3: Pop3Store
    private lateinit var actions: Pop3Actions
    private lateinit var syncer: Pop3Syncer
    private val config = Pop3Config("localhost", 995, MailSecurity.TLS, "user", "secret")
    private val server = mutableListOf<CMsg>()
    private var rule = Pop3Rule()
    private var now = START

    /** Numbers of every DELE the server was sent, in order. */
    private val dele = mutableListOf<Int>()
    private var quits = 0
    private val logged = mutableListOf<String>()
    private var failDeleAt = Int.MAX_VALUE
    private var tamper = false
    private val bigSizes = HashMap<Int, Long>()

    private val client = object : Pop3Client {
        override suspend fun list(config: Pop3Config): Pop3Listing = throw UnsupportedOperationException()

        /** As the real client: the server drops every DELE unless the work ends normally (QUIT). */
        override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> {
            val session = FakeSession(server.toList())
            val value = work(session)
            quits++
            val gone = session.pending.toSet()
            server.removeAll { m -> session.msgs.indexOf(m) + 1 in gone }
            return Pop3Outcome.Done(value)
        }
    }

    private inner class FakeSession(val msgs: List<CMsg>) : Pop3Session {
        val pending = mutableListOf<Int>()
        override val items = msgs.mapIndexed { i, m -> Pop3Item(i + 1, m.uidl) }
        override val loginDelaySeconds: Int? = null
        override suspend fun sizes() = msgs.mapIndexed { i, m -> (i + 1) to (bigSizes[i + 1] ?: m.raw.length.toLong()) }.toMap()

        override suspend fun headers(number: Int): ByteArray =
            (msgs[number - 1].raw.substringBefore("\r\n\r\n") + "\r\n\r\n").toByteArray()

        override suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean {
            into.write((msgs[number - 1].raw + if (tamper) "x" else "").toByteArray())
            return true
        }

        override suspend fun delete(number: Int) {
            dele += number
            if (dele.size == failDeleAt) throw Pop3UnavailableException("cut")
            pending += number
        }
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("pop3-cleanup.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "pop3-cleanup.db").allowMainThreadQueries().build()
        mails = CleanupDiskStore(db)
        files = Pop3Files(tmp.newFolder("pop3"))
        pop3 = Pop3Store(db, mails, files, { now })
        actions = Pop3Actions(db, files)
        syncer = Pop3Syncer(
            client, { if (it == "a") config else null }, CleanupStates(), pop3, { rule }, db, { _, e -> logged += e }, { now }, { },
        )
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0)) }
    }

    @After fun tearDown() { db.close() }

    private fun raw(id: String) =
        "Message-ID: <$id@example.test>\r\nDate: Mon, 01 Jan 2024 10:00:00 +0000\r\nFrom: f <f@example.test>\r\nSubject: s $id\r\n\r\nbody $id"

    private fun add(count: Int) {
        val from = server.size + 1
        for (i in from until from + count) server += CMsg("u$i", raw("m$i"))
    }

    /** A fetch as the account syncer ends it: what was reported is announced. */
    private fun sync() = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) mails.announced(mails.unannounced("a")) } }
    private fun rows() = runBlocking { db.pop3MailDao().forAccount("a") }
    private fun row(uidl: String) = rows().single { it.uidl == uidl }

    /** What the user does for "delete for good". */
    private fun purge(uidl: String) {
        val r = row(uidl)
        val ref = RemoteMailRef("INBOX", r.source!!.removeSuffix(".eml"), r.messageId, 0)
        runBlocking { actions.delete("a", ref) }
    }

    /** The parser may still hold the file until the next collection; Windows cannot delete an open file. */
    private fun release() {
        System.gc()
        Thread.sleep(200)
        System.runFinalization()
    }

    private fun sourceFile(uidl: String): File {
        release()
        return files.file("a", row(uidl).source!!)
    }

    @Test fun defaultNeverDeletes() {
        add(3)
        repeat(10) {
            assertEquals(SyncResult.Ok(0), sync())
            if (it == 3) purge("u1")
        }
        assertEquals(RowState.DELETED, row("u1").state)
        assertTrue(dele.isEmpty())
        assertEquals(3, server.size)
        assertEquals(10, quits)
    }

    @Test fun afterFetchDeletes() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(3)
        sync()
        assertEquals(listOf(1, 2, 3), dele)
        assertTrue(server.isEmpty())
        assertEquals(3, rows().count { it.state == RowState.STORED })
    }

    @Test fun sourceMissing() {
        add(4)
        sync()
        sourceFile("u2").delete()
        val cut = sourceFile("u3")
        cut.writeBytes(cut.readBytes().copyOf(10))
        // A file of the same length with other content is no good either.
        val altered = sourceFile("u4")
        altered.writeBytes(ByteArray(altered.length().toInt()) { 'z'.code.toByte() })
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        sync()
        assertEquals(listOf(1), dele)
        assertEquals(listOf("u2", "u3", "u4"), server.map { it.uidl })
    }

    @Test fun fullDiskNoDelete() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(3)
        mails.full = true
        assertEquals(SyncResult.Failed, sync())
        assertTrue(dele.isEmpty())
        assertEquals(0, quits)
        assertEquals(3, server.size)
    }

    @Test fun afterDays() {
        add(2)
        sync()
        rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 14)
        now = START + 14 * DAY - HOUR
        sync()
        assertTrue(dele.isEmpty())
        now = START + 14 * DAY
        sync()
        assertEquals(listOf(1, 2), dele)
    }

    @Test fun invalidDaysNeverDelete() {
        add(2)
        sync()
        for (days in listOf(0, -1, 366)) {
            rule = Pop3Rule(Pop3Keep.AFTER_DAYS, days)
            now += 400 * DAY
            sync()
        }
        assertTrue(dele.isEmpty())
    }

    @Test fun withLocal() {
        rule = Pop3Rule(Pop3Keep.KEEP, withLocal = true)
        add(3)
        sync()
        purge("u1")
        // u2 only sits in the trash: the row stays STORED.
        sync()
        assertEquals(listOf(1), dele)
        assertEquals(listOf("u2", "u3"), server.map { it.uidl })
        sync()
        assertEquals(listOf(1), dele)
    }

    @Test fun withLocalOff() {
        add(3)
        sync()
        purge("u1")
        purge("u2")
        sync()
        assertTrue(dele.isEmpty())
    }

    @Test fun duplicateUidlIsKept() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        server += CMsg("u1", raw("m1"))
        server += CMsg("u1", raw("m1"))
        server += CMsg("u3", raw("m3"))
        sync()
        assertEquals(listOf(3), dele)
        assertEquals(listOf("u1", "u1"), server.map { it.uidl })
    }

    @Test fun matchedIsCompared() {
        add(6)
        sync()
        server.forEachIndexed { i, m -> m.uidl = "n$i" }
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        tamper = true
        sync()
        assertTrue(rows().all { it.matched })
        assertTrue(dele.isEmpty())
        assertEquals(6, server.size)
        // The row keeps its mark: the next run compares again, now with the same bytes.
        tamper = false
        sync()
        assertEquals((1..6).toList(), dele)
    }

    @Test fun matchedDeletedMarkerIsCompared() {
        rule = Pop3Rule(Pop3Keep.KEEP, withLocal = true)
        add(6)
        sync()
        purge("u1")
        server.forEachIndexed { i, m -> m.uidl = "n$i" }
        tamper = true
        sync()
        assertTrue(dele.isEmpty())
        tamper = false
        sync()
        assertEquals(listOf(1), dele)
    }

    @Test fun errorDropsAll() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(3)
        failDeleAt = 2
        assertEquals(SyncResult.Failed, sync())
        assertEquals(listOf(1, 2), dele)
        assertEquals(0, quits)
        assertEquals(3, server.size)
        failDeleAt = Int.MAX_VALUE
        dele.clear()
        sync()
        assertEquals(listOf(1, 2, 3), dele)
        assertEquals(1, quits)
        assertTrue(server.isEmpty())
    }

    @Test fun olderAndTooLargeStay() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(205)
        bigSizes[205] = 101 * MIB
        sync()
        assertEquals(RowState.TOO_LARGE, row("u205").state)
        assertEquals(5, rows().count { it.state == RowState.OLDER })
        assertEquals((6..204).toList(), dele)
        assertEquals(listOf("u1", "u2", "u3", "u4", "u5", "u205"), server.map { it.uidl })
    }

    @Test fun emptiedServerGetsNewMailsAsNormal() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(5)
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(server.isEmpty())
        dele.clear()
        for (i in 1..5) server += CMsg("x$i", raw("n$i"))
        // Nothing matches a stored mail: these are new mails, counted and not quiet, and no uidl-reset is logged.
        assertEquals(SyncResult.Ok(5), sync())
        assertEquals(0, rows().count { it.state == RowState.OLDER })
        assertEquals(10, rows().count { it.state == RowState.STORED })
        assertTrue(rows().filter { it.uidl!!.startsWith("x") }.none { it.quiet || it.matched })
        assertTrue("uidl-reset" !in logged)
        assertEquals((1..5).toList(), dele)
        assertTrue(server.isEmpty())
    }

    @Test fun unmatchedNewServerKeepsFirstFetchLimit() {
        add(5)
        sync()
        server.clear()
        for (i in 1..1000) server += CMsg("x$i", raw("n$i"))
        assertEquals(SyncResult.Ok(200), sync())
        assertEquals(205, rows().count { it.state == RowState.STORED })
        assertEquals(800, rows().count { it.state == RowState.OLDER })
        assertTrue(rows().filter { it.state == RowState.OLDER }.all { it.quiet })
        assertTrue("uidl-reset" !in logged)
        // The newest 200 by number were fetched.
        assertTrue(rows().filter { it.state == RowState.STORED && it.uidl!!.startsWith("x") }.all { it.uidl!!.removePrefix("x").toInt() > 800 })
    }

    @Test fun tooLargeMarkerStays() {
        rule = Pop3Rule(Pop3Keep.KEEP, withLocal = true)
        add(3)
        bigSizes[3] = 101 * MIB
        sync()
        purge("u3")
        purge("u1")
        sync()
        // The mail never fetched whole is not deleted for good on the server, the fetched one is.
        assertEquals(listOf(1), dele)
        assertEquals(RowState.DELETED, row("u3").state)
    }

    @Test fun eventsOnlyAfterQuit() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(2)
        failDeleAt = 1
        sync()
        assertTrue(logged.isEmpty())
        failDeleAt = Int.MAX_VALUE
        sync()
        assertEquals(listOf("server-delete"), logged)
    }

    @Test fun reusedUidlIsANewMail() {
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        add(1)
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(server.isEmpty())
        // The server hands out the same UIDL again for another mail.
        server += CMsg("u1", raw("other"))
        dele.clear()
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(2, rows().count { it.state == RowState.STORED })
        assertTrue(rows().any { it.messageId == "<other@example.test>" })
        assertEquals(listOf(1), dele)
    }

    @Test fun nothingIsDeletedUnfetched() {
        add(1)
        sync()
        // Another mail now sits under the stored UIDL; the stored one was not fetched in this session.
        server[0] = CMsg("u1", raw("other"))
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        sync()
        assertTrue(dele.isEmpty())
        assertEquals(1, server.size)
        assertTrue("delete-skipped" in logged)
    }

    @Test fun deletablePure() {
        val items = listOf(Pop3Item(1, "a"), Pop3Item(2, "b"))
        fun r(uidl: String, state: RowState, fetched: Long? = START, matched: Boolean = false) = Pop3MailEntity(
            id = items.indexOfFirst { it.uidl == uidl }.toLong() + 1, accountId = "a", uidl = uidl, mailId = 1, messageId = "m", date = 1,
            source = "s", sha256 = "h", state = state, quiet = false, matched = matched, fetchedAt = fetched,
        )
        val stored = listOf(r("a", RowState.STORED), r("b", RowState.STORED))
        assertTrue(deletable(Pop3Rule(), items, stored, START + 99 * DAY) { true }.isEmpty())
        assertEquals(items, deletable(Pop3Rule(Pop3Keep.AFTER_FETCH), items, stored, START) { true })
        assertTrue(deletable(Pop3Rule(Pop3Keep.AFTER_FETCH), items, stored, START) { false }.isEmpty())
        assertEquals(
            listOf(items[1]), deletable(Pop3Rule(Pop3Keep.AFTER_FETCH), items, stored, START) { it.uidl == "b" },
        )
        // Not fetched, not on the server, wrong state: never.
        val odd = listOf(r("a", RowState.OLDER), r("b", RowState.STORED, fetched = null))
        assertTrue(deletable(Pop3Rule(Pop3Keep.AFTER_FETCH), items, odd, START) { true }.isEmpty())
        assertTrue(deletable(Pop3Rule(Pop3Keep.AFTER_FETCH), listOf(Pop3Item(7, "x")), stored, START) { true }.isEmpty())
    }
}
