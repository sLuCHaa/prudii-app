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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val active = AtomicInteger()
    val maxActive = AtomicInteger()
    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        calls += mail.accountId
        val now = active.incrementAndGet()
        maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
        try {
            script(mail, steps)?.let { return it }
            steps.handOver()
            delay(2)
            server.take(messageId)
            order += messageId
            return SendResult.Sent
        } finally {
            active.decrementAndGet()
        }
    }
}

private class FakeBox(val server: FakeServer, override val canLook: Boolean = true, val hasFolder: Boolean = true) : SentBox {
    var finds = 0
    var fileCalls = 0
    var fileScript: (Int) -> Filed = { Filed.DONE }

    /** Runs first in every find; may hang or throw. */
    var findHook: suspend () -> Unit = {}

    /** Replaces the answer of the n-th find. */
    var lookScript: (Int) -> Lookup? = { null }
    override suspend fun find(mail: OutgoingMail): Lookup {
        finds++
        findHook()
        lookScript(finds)?.let { return it }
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
    private var mailHook: suspend (OutboxEntity) -> Unit = {}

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
            mailHook(row)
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


    @Test fun stopAtOnceNeverLetsASendRunOn() = runBlocking {
        repeat(60) {
            server.delivered.clear(); server.sentFolder.clear(); server.copies.clear(); sender.calls.clear()
            queued()
            val r = runner()
            val job = async(Dispatchers.Default) { r.run() }
            r.stop("a", 5_000)
            val callsAtStop = sender.calls.size
            val deliveredAtStop = server.delivered.size
            job.await()
            assertEquals("a send began after stop returned", callsAtStop, sender.calls.size)
            assertEquals("a mail went out after stop returned", deliveredAtStop, server.delivered.size)
        }
    }

    @Test fun stopWaitsForTheChildOfACancelledWorker() = runBlocking {
        val settled = CompletableDeferred<Unit>()
        val running = CompletableDeferred<Unit>()
        val slow = FakeSender(server) { _, steps ->
            steps.handOver()
            running.complete(Unit)
            try { awaitCancellation() } finally { withContext(NonCancellable) { delay(300); settled.complete(Unit) } }
        }
        queued()
        val r = runner(mailSender = slow)
        val worker = launch(Dispatchers.Default) { r.run() }
        running.await()
        worker.cancel()
        delay(100)
        r.stop("a", 10_000)
        assertTrue("stop returned before the send had settled", settled.isCompleted)
        worker.join()
    }

    @Test fun aStoppedAccountDoesNotMakeTheWorkerLoop() = runBlocking {
        queued("a")
        val r = runner()
        r.stop("a", 100)
        assertEquals(null, r.run())
        assertTrue(server.delivered.isEmpty())
        // Another account still counts.
        queued("b")
        assertEquals(null, r.run())
        assertEquals(1, server.delivered.size)
    }

    @Test fun resumeSendsAgain() = runBlocking {
        queued("a")
        val r = runner()
        r.stop("a", 100)
        r.run()
        assertTrue(server.delivered.isEmpty())
        r.resume("a")
        r.run()
        assertEquals(1, server.delivered.size)
    }

    @Test fun twoWorkers() = runBlocking {
        repeat(20) { queued() }
        val r = runner()
        listOf(async(Dispatchers.Default) { r.run() }, async(Dispatchers.Default) { r.run() }).awaitAll()
        assertEquals(20, server.delivered.size)
        assertEquals(20, server.delivered.toSet().size)
        assertEquals(20, server.copies.toSet().size)
        assertEquals(20, server.copies.size)
        assertEquals(1, sender.maxActive.get())
        assertTrue(rows().isEmpty())
    }

    @Test fun twoRunnersOneAccountAtATime() = runBlocking {
        repeat(20) { queued() }
        val one = runner()
        val two = runner()
        listOf(async(Dispatchers.Default) { one.run() }, async(Dispatchers.Default) { two.run() }).awaitAll()
        assertEquals(20, server.delivered.toSet().size)
        assertEquals(20, server.delivered.size)
        assertEquals(20, server.copies.size)
        assertEquals(1, sender.maxActive.get())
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
        // The look comes after the first wait, not at once.
        val id = queued()
        sender.script = { mail, steps -> steps.handOver(); server.take(mail.messageId); SendResult.Unclear }
        val r = runner()
        r.run()
        assertEquals(OutboxState.UNCERTAIN, row(id)!!.state)
        assertEquals(0, box.finds)
        now += 11_000; r.run()
        assertEquals(1, server.delivered.size)
        assertEquals(null, row(id))
        assertEquals(0, server.copies.size)
        assertEquals(1, sender.calls.size)
    }

    /** The kinds differ in what "found" means: IMAP by Message-ID in Sent, Gmail without an own folder, Outlook by own header. */
    @Test fun unclearThenFoundPerKind() = runBlocking {
        for (kind in listOf("imap", "gmail", "outlook")) {
            server.delivered.clear(); server.sentFolder.clear(); server.copies.clear()
            val id = queued()
            box = FakeBox(server, hasFolder = kind != "gmail")
            if (kind == "gmail") box.lookScript = { _ -> Lookup.FOUND }
            if (kind == "outlook") box.lookScript = { n -> if (n == 1) Lookup.UNKNOWN else null }
            sender.script = { mail, steps -> steps.handOver(); server.take(mail.messageId); SendResult.Unclear }
            val r = runner()
            r.run()
            now += 11_000; r.run()
            if (kind == "outlook") {
                // UNKNOWN is no look: the same wait again, then found.
                assertEquals(0, row(id)!!.checks)
                now += 11_000; r.run()
            }
            assertEquals(kind, null, row(id))
            assertEquals(kind, 1, server.delivered.size)
            assertEquals(kind, 0, server.copies.size)
        }
    }

    @Test fun unclearNotFound() = runBlocking {
        val id = queued()
        sender.script = { _, steps -> steps.handOver(); SendResult.Unclear }
        val r = runner()
        r.run()
        // Three looks: after 10 s, then 1 min, then 5 min.
        assertEquals(0, row(id)!!.checks)
        now += 11_000; r.run()
        assertEquals(1, row(id)!!.checks)
        now += 30_000; r.run()
        assertEquals(1, row(id)!!.checks)
        now += 31_000; r.run()
        assertEquals(2, row(id)!!.checks)
        now += 200_000; r.run()
        assertEquals(2, row(id)!!.checks)
        now += 101_000; r.run()
        val item = store.all().first().single()
        assertEquals(MAX_CHECKS, item.mail.checks)
        assertTrue(item.asks(now))
        repeat(100) { now += 60 * MIN; r.run() }
        assertEquals(0, server.delivered.size)
        assertEquals(1, sender.calls.size)
        assertEquals(OutboxState.UNCERTAIN, row(id)!!.state)
    }

    @Test fun killedDuringResendLook() = runBlocking {
        val before = insertRow(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        server.delivered += before.messageId
        assertTrue(store.resend(before.id))
        box.findHook = { throw Killed() }
        try { runner().run() } catch (_: Killed) {}
        box.findHook = {}
        val again = runner(OutboxStore(db, root, draftsRoot, { now }, "p2"))
        repeat(3) { again.run(); now += 6 * MIN }
        assertEquals(1, server.delivered.size)
        assertEquals(OutboxState.UNCERTAIN, row(before.id)!!.state)
    }

    @Test fun killedAfterClearHandOver() = runBlocking {
        val before = insertRow(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        assertTrue(store.resend(before.id))
        sender.script = { _, _ -> throw Killed() }
        try { runner().run() } catch (_: Killed) {}
        assertEquals(false, row(before.id)!!.handedOver)
        sender.script = { _, _ -> null }
        val again = runner(OutboxStore(db, root, draftsRoot, { now }, "p2"))
        repeat(2) { again.run(); now += 6 * MIN }
        assertEquals(1, server.delivered.size)
        assertEquals(null, row(before.id))
    }

    @Test fun cancelledInMailGoesBackToQueue() = runBlocking {
        val id = queued()
        mailHook = { awaitCancellation() }
        val job = launch(Dispatchers.Default) { runner().run() }
        while (row(id)!!.state != OutboxState.SENDING) delay(5)
        job.cancelAndJoin()
        assertEquals(OutboxState.QUEUED, row(id)!!.state)
        assertEquals(0, row(id)!!.attempts)
        mailHook = {}
        runner().run()
        assertEquals(1, server.delivered.size)
    }

    @Test fun thrownInMailGoesBackCounted() = runBlocking {
        val a = queued("a")
        queued("b")
        mailHook = { if (it.accountId == "a") throw IllegalStateException("boom") }
        val r = runner()
        r.run()
        assertEquals(OutboxState.QUEUED, row(a)!!.state)
        assertEquals(1, row(a)!!.attempts)
        // Another account is not stopped.
        assertEquals(1, server.delivered.size)
        mailHook = {}
        now += 2 * MIN; r.run()
        assertEquals(2, server.delivered.size)
    }

    @Test fun cancelledInResendLookIsAskedAgain() = runBlocking {
        val before = insertRow(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        assertTrue(store.resend(before.id))
        val inLook = CompletableDeferred<Unit>()
        box.findHook = { inLook.complete(Unit); awaitCancellation() }
        val job = launch(Dispatchers.Default) { runner().run() }
        inLook.await()
        job.cancelAndJoin()
        assertEquals(OutboxState.UNCERTAIN, row(before.id)!!.state)
        assertEquals(0, sender.calls.size)
    }

    @Test fun thrownInFindIsNotHeld() = runBlocking {
        val before = insertRow(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        assertTrue(store.resend(before.id))
        // A throwing find is "could not look": the row is not held and nothing is sent.
        box.findHook = { throw IllegalStateException("boom") }
        runner().run()
        assertEquals(OutboxState.UNCERTAIN, row(before.id)!!.state)
        assertEquals(0, sender.calls.size)
    }

    @Test fun cancelAfterDeliveryKeepsSent() = runBlocking {
        val id = queued()
        val ref = CompletableDeferred<Job>()
        sender.script = { mail, steps ->
            steps.handOver(); server.take(mail.messageId)
            withContext(NonCancellable) { ref.await().cancel(); delay(50) }
            SendResult.Sent
        }
        val job = launch(Dispatchers.Default) { runner().run() }
        ref.complete(job)
        job.join()
        assertEquals(1, server.delivered.size)
        assertEquals(OutboxState.SENT, row(id)!!.state)
    }

    @Test fun longRetryAfterIsCapped() = runBlocking {
        val id = queued()
        sender.script = { _, _ -> SendResult.Later(offline = false, notBefore = now + 86_400_000L) }
        val r = runner()
        r.run()
        assertEquals(now + 60 * MIN, row(id)!!.notBefore)
        assertEquals(1, row(id)!!.attempts)
        r.run()
        assertEquals(1, sender.calls.size)
        sender.script = { _, _ -> SendResult.Later(offline = true, notBefore = now + 86_400_000L) }
        now += 61 * MIN
        r.run()
        assertEquals(now + 60 * MIN, row(id)!!.notBefore)
        assertEquals(1, row(id)!!.attempts)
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
        sender.script = { mail, _ ->
            if (mail.accountId == "a") SendResult.NeedsLogin else null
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
        val expected = ids.map { row(it)!!.messageId }
        runner().run()
        assertEquals(expected, sender.order.toList())
    }
}
