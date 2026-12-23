package com.prudii.mail.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.DraftStore
import com.prudii.mail.data.MAX_CHECKS
import com.prudii.mail.data.OutboxStore
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.asks
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.mail.send.Filed
import com.prudii.mail.mail.send.Lookup
import com.prudii.mail.mail.send.MailSender
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.SendResult
import com.prudii.mail.mail.send.SendSteps
import com.prudii.mail.mail.send.SentBox
import com.prudii.mail.rules.Recipient
import java.io.File
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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

/** Stands for the process dying: an Error is not caught by the runner. */
private class Killed : Error()

private class FakeServer {
    val delivered: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val sentFolder: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val copies: MutableList<String> = Collections.synchronizedList(mutableListOf())
    fun take(id: String) { delivered += id; sentFolder += id }
}

/** [script] returns a result to stop the normal path (hand over, deliver, Sent), or null to take it. */
private class FakeSender(val server: FakeServer, var script: suspend (OutgoingMail, SendSteps) -> SendResult? = { _, _ -> null }) : MailSender {
    val order: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        calls += mail.accountId
        script(mail, steps)?.let { return it }
        steps.handOver()
        server.take(messageId)
        order += messageId
        return SendResult.Sent
    }
}

private class FakeBox(val server: FakeServer, override val canLook: Boolean = true, val hasFolder: Boolean = true) : SentBox {
    var finds = 0
    var fileCalls = 0
    var fileScript: (Int) -> Filed = { Filed.DONE }
    override suspend fun find(mail: OutgoingMail): Lookup {
        finds++
        if (!hasFolder) return Lookup.MISSING
        return if (mail.messageId in server.sentFolder) Lookup.FOUND else Lookup.MISSING
    }
    override suspend fun file(mail: OutgoingMail): Filed {
        fileCalls++
        val result = fileScript(fileCalls)
        if (result == Filed.DONE) server.copies += mail.messageId
        return result
    }
}

@RunWith(RobolectricTestRunner::class)
class OutboxRunnerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var draftsRoot: File
    private lateinit var drafts: DraftStore
    private lateinit var store: OutboxStore
    private var now = START
    private val server = FakeServer()
    private val sender = FakeSender(server)
    private var box = FakeBox(server)
    private val login = Collections.synchronizedSet(mutableSetOf<String>())
    private var limit = ATTEMPT_LIMIT_MILLIS

    @Before fun setUp() = runBlocking {
        base = File(context.cacheDir, "runner-test-${System.nanoTime()}")
        root = File(base, "outbox")
        draftsRoot = File(base, "drafts")
        db = openOpDb()
        db.account("a")
        db.account("b")
        drafts = DraftStore(db, draftsRoot) { now }
        store = OutboxStore(db, root, draftsRoot, { now }, "p1")
    }

    @After fun tearDown() { db.close(); base.deleteRecursively() }

    private fun runner(s: OutboxStore = store, mailSender: MailSender = sender, sentBox: SentBox? = box) = OutboxRunner(
        store = s,
        sender = { mailSender },
        sentBox = { sentBox },
        mail = { row ->
            OutgoingMail(
                row.accountId, row.messageId, "me@example.test", listOf("to@example.test"), emptyList(), File(root, row.source), emptyList(), {},
                row.remoteId, row.remoteReady,
            )
        },
        cleanup = {},
        needsLogin = { it in login },
        clock = { now },
        attemptLimitMillis = limit,
    )

    private suspend fun queued(account: String = "a"): Long {
        val d = drafts.create(
            DraftEntity(
                accountId = account, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("x@example.test")), cc = emptyList(), bcc = emptyList(), subject = "s", text = "hello", quoteText = null,
                quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
        now += 1
        return (store.queue(d, "m$d@example.test", 0) { it.writeText("mail") } as QueueMail.Queued).id
    }

    private suspend fun rows() = db.outboxDao().all().sortedBy { it.id }
    private suspend fun row(id: Long) = db.outboxDao().byId(id)

    /** A row the way a run left it. */
    private suspend fun insertRow(state: OutboxState, handedOver: Boolean, checks: Int = 0): OutboxEntity {
        val id = queued()
        val raw = row(id)!!
        db.openHelper.writableDatabase.execSQL(
            "UPDATE outbox SET state = '${state.name}', handedOver = ${if (handedOver) 1 else 0}, checks = $checks, notBefore = 0, changedAt = $now WHERE id = $id",
        )
        return raw.copy(state = state, handedOver = handedOver)
    }

    @Test fun twoWorkers() = runBlocking {
        repeat(20) { queued() }
        val r = runner()
        listOf(async(Dispatchers.Default) { r.run() }, async(Dispatchers.Default) { r.run() }).awaitAll()
        assertEquals(20, server.delivered.size)
        assertEquals(20, server.delivered.toSet().size)
        assertTrue(rows().isEmpty())
    }

    @Test fun killedAnywhere() = runBlocking {
        for (point in 0..2) {
            server.delivered.clear(); server.sentFolder.clear(); server.copies.clear()
            val id = queued()
            val dying = FakeSender(server) { mail, steps ->
                if (point == 0) throw Killed()
                steps.handOver()
                if (point == 1) throw Killed()
                server.take(mail.messageId)
                throw Killed()
            }
            try { runner(mailSender = dying).run() } catch (_: Killed) {}
            // A new process: new owner, new runner.
            val second = OutboxStore(db, root, draftsRoot, { now }, "p${point + 2}")
            val again = runner(second)
            repeat(6) { again.run(); now += 6 * MIN }
            assertTrue("at most one mail", server.delivered.size <= 1)
            val left = row(id)
            when (point) {
                0 -> { assertEquals(1, server.delivered.size); assertEquals(null, left) }
                1 -> {
                    assertEquals(0, server.delivered.size)
                    assertEquals(OutboxState.UNCERTAIN, left!!.state)
                    assertTrue(store.all().first().single { it.mail.id == id }.asks(now))
                    store.discard(id)
                }
                else -> { assertEquals(1, server.delivered.size); assertEquals(null, left) }
            }
        }
    }

    @Test fun unclearThenFound() = runBlocking {
        val id = queued()
        sender.script = { mail, steps -> steps.handOver(); server.take(mail.messageId); SendResult.Unclear }
        runner().run()
        assertEquals(1, server.delivered.size)
        assertEquals(null, row(id))
        assertEquals(0, server.copies.size)
    }

    @Test fun unclearNotFound() = runBlocking {
        val id = queued()
        sender.script = { _, steps -> steps.handOver(); SendResult.Unclear }
        val r = runner()
        r.run()
        assertEquals(1, row(id)!!.checks)
        now += 11_000; r.run()
        now += 61_000; r.run()
        val item = store.all().first().single()
        assertEquals(MAX_CHECKS, item.mail.checks)
        assertTrue(item.asks(now))
        repeat(100) { now += 60 * MIN; r.run() }
        assertEquals(0, server.delivered.size)
        assertEquals(1, sender.calls.size)
        assertEquals(OutboxState.UNCERTAIN, row(id)!!.state)
    }

    @Test fun pop3AsksAtOnce() = runBlocking {
        box = FakeBox(server, canLook = false)
        val id = queued()
        sender.script = { _, steps -> steps.handOver(); SendResult.Unclear }
        runner().run()
        assertEquals(0, box.finds)
        assertTrue(store.all().first().single { it.mail.id == id }.asks(now))
    }

    private suspend fun resendCase(inSent: Boolean, canLook: Boolean = true, hasFolder: Boolean = true): Pair<Long, Int> {
        box = FakeBox(server, canLook, hasFolder)
        val before = insertRow(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        server.delivered += before.messageId
        if (inSent) server.sentFolder += before.messageId
        assertTrue(store.resend(before.id))
        runner().run()
        return before.id to server.delivered.count { it == before.messageId }
    }

    @Test fun resendLooksFirst() = runBlocking {
        val (found, n1) = resendCase(inSent = true)
        assertEquals(1, n1); assertEquals(null, row(found))
        server.delivered.clear(); server.sentFolder.clear()
        val (_, n2) = resendCase(inSent = false)
        assertEquals(2, n2)
        server.delivered.clear()
        val (_, n3) = resendCase(inSent = false, canLook = false)
        assertEquals(2, n3)
        server.delivered.clear()
        val (_, n4) = resendCase(inSent = false, hasFolder = false)
        assertEquals(2, n4)
    }

    @Test fun offline() = runBlocking {
        val id = queued()
        sender.script = { _, _ -> SendResult.Later(offline = true) }
        val r = runner()
        repeat(50) { r.run(); now += 2 * MIN }
        val row = row(id)!!
        assertEquals(0, row.attempts)
        assertEquals(OutboxState.QUEUED, row.state)
    }

    @Test fun loginOnce() = runBlocking {
        val mine = List(5) { queued("a") }
        List(2) { queued("b") }
        sender.script = { mail, steps ->
            if (mail.accountId == "a") { login += "x"; SendResult.NeedsLogin } else null
        }
        runner().run()
        assertEquals(1, sender.calls.count { it == "a" })
        mine.forEach { assertEquals(OutboxState.FAILED, row(it)!!.state); assertEquals(OutboxReason.LOGIN, row(it)!!.reason) }
        assertEquals(2, server.delivered.size)
    }

    @Test fun slow() = runBlocking {
        limit = 150
        val id = queued()
        sender.script = { _, _ -> delay(60_000); null }
        val r = runner()
        r.run()
        assertEquals(OutboxState.QUEUED, row(id)!!.state)
        assertEquals(OutboxReason.TOO_SLOW, row(id)!!.reason)
        now += 2 * MIN; r.run()
        assertEquals(OutboxState.QUEUED, row(id)!!.state)
        now += 6 * MIN; r.run()
        assertEquals(OutboxState.FAILED, row(id)!!.state)
        assertEquals(OutboxReason.TOO_SLOW, row(id)!!.reason)
        assertEquals(3, sender.calls.size)
        assertEquals(0, server.delivered.size)
    }

    @Test fun slowAfterHandOverIsNotCut() = runBlocking {
        limit = 150
        val id = queued()
        sender.script = { mail, steps -> steps.handOver(); delay(500); server.take(mail.messageId); SendResult.Sent }
        runner().run()
        assertEquals(1, server.delivered.size)
        assertEquals(null, row(id))
    }

    @Test fun copyFails() = runBlocking {
        val id = queued()
        box.fileScript = { n -> if (n <= 3) Filed.LATER else Filed.DONE }
        val r = runner()
        repeat(6) { r.run(); now += 20 * MIN }
        assertEquals(1, server.delivered.size)
        assertEquals(1, server.copies.size)
        assertEquals(4, box.fileCalls)
        assertEquals(null, row(id))
    }

    @Test fun keepsOrder() = runBlocking {
        val ids = List(3) { queued() }
        runner().run()
        assertEquals(ids.map { "m" + (it) + "@example.test" }.size, sender.order.size)
        assertEquals(sender.order.sortedBy { it.removePrefix("m").substringBefore('@').toLong() }, sender.order.toList())
        assertFalse(sender.order.isEmpty())
    }
}
