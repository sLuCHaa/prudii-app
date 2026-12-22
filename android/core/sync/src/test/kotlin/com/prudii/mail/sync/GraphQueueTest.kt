package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.OpState
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.graph.FakeGraphMailbox
import com.prudii.mail.mail.graph.GraphActions
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphMailClient
import com.prudii.mail.mail.graph.GraphSyncer
import com.prudii.mail.mail.graph.GraphUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L
private const val HOUR = 60 * 60 * 1000L

private class QueueTokens : TokenProvider {
    var result: TokenResult = TokenResult.Ok("token")
    override suspend fun token(accountId: String, use: TokenUse) = result
    override suspend fun refused(accountId: String, use: TokenUse) {}
}

@RunWith(RobolectricTestRunner::class)
class GraphQueueTest {
    private lateinit var db: AppDatabase
    private val box = FakeGraphMailbox()
    private val tokens = QueueTokens()
    private var now = NOW
    private var lostAnswers = false
    private lateinit var syncer: GraphSyncer
    private lateinit var runner: PendingOpRunner
    private lateinit var queue: MailActions

    /** The server does the move, but the answer never arrives. */
    private val wire = object : GraphMailClient by box {
        override suspend fun move(token: String, id: String, folderId: String): String {
            val moved = box.move(token, id, folderId)
            if (lostAnswers) throw GraphUnavailableException(ConnectionTrouble.UNREACHABLE)
            return moved
        }
    }

    @Before fun setUp() = runBlocking {
        db = openOpDb()
        db.account("a", AccountKind.OUTLOOK)
        box.folder("INBOX", "Inbox", wellKnown = "inbox")
        box.folder("ARCH", "Archive", wellKnown = "archive")
        val calls = GraphCalls(tokens, wire)
        syncer = GraphSyncer(calls, MailStore(db), db, { now }, {})
        val actions = GraphActions(calls, { now }, {})
        runner = PendingOpRunner(db, { if (it == AccountKind.OUTLOOK) actions else null }, RecordedEvents()) { now }
        queue = MailActions(db, { now }) { _, _ -> }
    }

    @After fun tearDown() { db.close() }

    private suspend fun folderId(path: String) = db.folderDao().folders("a").first { it.path == path }.id
    private suspend fun rows() = db.query("SELECT id FROM mails", emptyArray()).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
    private suspend fun sync() = assertEquals(SyncResult.Ok(0), syncer.sync("a"))

    private suspend fun inboxMail(): Long {
        box.add("INBOX", NOW - HOUR, id = "m1")
        sync()
        return db.mailDao().byRemote(folderId("INBOX"), "m1")!!.id
    }

    private suspend fun assertArchivedAndRead(mail: Long) {
        val all = rows()
        assertEquals(listOf(mail), all)
        val row = db.mailDao().byId(mail)!!
        assertEquals(folderId("ARCH"), row.folderId)
        assertTrue(row.read)
        assertEquals("ARCH", box.msgs.getValue("m1").folder)
        assertTrue(db.pendingOpDao().forMail(mail).isEmpty())
    }

    @Test fun syncerAndActions() = runBlocking {
        val mail = inboxMail()
        // Offline: the archive action waits.
        tokens.result = TokenResult.Offline
        queue.archive(setOf(mail))
        now += HOUR
        assertEquals(1, runner.run("a").waiting)
        // At the PC the mail is marked as read; then the device is online again.
        box.markRead("m1", true)
        tokens.result = TokenResult.Ok("token")
        now += HOUR
        assertEquals(1, runner.run("a").done)
        sync()
        assertArchivedAndRead(mail)
        assertEquals(listOf("move"), box.changes)
    }

    @Test fun syncBetweenAskAndSend() = runBlocking {
        val mail = inboxMail()
        queue.archive(setOf(mail))
        box.markRead("m1", true)
        sync()
        now += HOUR
        assertEquals(1, runner.run("a").done)
        sync()
        assertArchivedAndRead(mail)
    }

    @Test fun lostAnswerMovesOnce() = runBlocking {
        val mail = inboxMail()
        queue.archive(setOf(mail))
        lostAnswers = true
        now += HOUR
        assertEquals(1, runner.run("a").waiting)
        assertNotNull(db.pendingOpDao().forMail(mail).single())
        lostAnswers = false
        now += HOUR
        val result = runner.run("a")
        assertEquals(1, result.done)
        assertEquals(0, result.failed)
        sync()
        assertEquals(listOf("move"), box.changes)
        assertEquals(listOf(mail), rows())
        assertEquals(folderId("ARCH"), db.mailDao().byId(mail)!!.folderId)
        assertTrue(db.pendingOpDao().forMail(mail).none { it.state == OpState.FAILED })
    }
}
