package com.prudii.mail.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.DraftStore
import com.prudii.mail.data.OutboxStore
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.OutboxReason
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
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class OutboxTestApp : Application(), OutboxProvider {
    @Volatile override var outbox: OutboxRunner? = null
}

private class Server {
    val delivered: MutableList<String> = Collections.synchronizedList(mutableListOf())
}

private class Sender(val server: Server, var script: suspend (SendSteps) -> SendResult? = { null }) : MailSender {
    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        steps.handOver()
        script(steps)?.let { return it }
        server.delivered += messageId
        return SendResult.Sent
    }
}

private class Box : SentBox {
    override val canLook = true
    override suspend fun find(mail: OutgoingMail) = Lookup.MISSING
    override suspend fun file(mail: OutgoingMail) = Filed.DONE
}

@RunWith(RobolectricTestRunner::class)
@Config(application = OutboxTestApp::class)
class OutboxWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = context as OutboxTestApp
    private lateinit var db: AppDatabase
    private lateinit var base: File
    private lateinit var drafts: DraftStore
    private lateinit var store: OutboxStore
    private val server = Server()
    private val sender = Sender(server)
    private val scheduler get() = OutboxScheduler(context)

    @Before fun setUp() = runBlocking {
        // Real threads: a worker may run while the test goes on.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(Executors.newFixedThreadPool(4)).setTaskExecutor(Executors.newFixedThreadPool(2)).build(),
        )
        base = File(context.cacheDir, "worker-test-${System.nanoTime()}")
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.accountDao().insertAccount(com.prudii.mail.data.db.AccountEntity("a", AccountKind.IMAP, "a", 0, 0))
        drafts = DraftStore(db, File(base, "drafts")) { System.currentTimeMillis() }
        store = OutboxStore(db, File(base, "outbox"), File(base, "drafts"), System::currentTimeMillis, "p1")
        app.outbox = OutboxRunner(
            store = store, sender = { sender }, sentBox = { Box() },
            mail = { row ->
                OutgoingMail(row.accountId, row.messageId, "me@example.test", listOf("to@example.test"), emptyList(), File(base, "outbox/${row.source}"), emptyList(), {}, null, false)
            },
            cleanup = {}, needsLogin = { false }, clock = System::currentTimeMillis,
        )
    }

    @After fun tearDown() {
        db.close(); base.deleteRecursively(); WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private suspend fun queued(delay: Long = 0): Long {
        val d = drafts.create(
            DraftEntity(
                accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("x@example.test")), cc = emptyList(), bcc = emptyList(), subject = "s", text = "hello",
                quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
        return (store.queue(d, "m$d@example.test", delay) { it.writeText("mail") } as QueueMail.Queued).id
    }

    private fun infos(name: String) = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()
    private fun driver() = WorkManagerTestInitHelper.getTestDriver(context)!!

    private fun run(name: String) {
        val info = infos(name).first { !it.state.isFinished }
        driver().setAllConstraintsMet(info.id)
        driver().setInitialDelayMet(info.id)
    }

    /** Polls the work, not the CI. */
    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!check()) {
            assertTrue("timeout: $what", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    @Test fun neverCancelsItself() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        sender.script = { entered.complete(Unit); kotlinx.coroutines.withTimeout(10_000) { release.await() }; null }
        queued()
        scheduler.now()
        val first = infos(OUTBOX_NOW).single().id
        run(OUTBOX_NOW)
        kotlinx.coroutines.withTimeout(10_000) { entered.await() }

        // While it sends: a new trigger and a timer.
        scheduler.now()
        scheduler.later(1_000)

        assertEquals(WorkInfo.State.RUNNING, WorkManager.getInstance(context).getWorkInfoById(first).get()!!.state)
        release.complete(Unit)
        until("first work done") { WorkManager.getInstance(context).getWorkInfoById(first).get()!!.state == WorkInfo.State.SUCCEEDED }
        assertEquals(1, server.delivered.size)
        assertTrue(db.outboxDao().all().isEmpty())
    }

    @Test fun laterDoesNotBlock() = runBlocking {
        val hour = 60 * 60_000L
        queued(delay = hour)
        scheduler.now()
        run(OUTBOX_NOW)
        until("first run done") { infos(OUTBOX_NOW).all { it.state.isFinished } }
        assertEquals(0, server.delivered.size)
        // The wait is a timer that only wakes the sender; it is not cancelled by what follows.
        val timer = infos(OUTBOX_LATER).single()
        assertEquals(WorkInfo.State.ENQUEUED, timer.state)

        queued()
        scheduler.now()
        run(OUTBOX_NOW)
        until("second run done") { server.delivered.size == 1 && infos(OUTBOX_NOW).all { it.state.isFinished } }
        assertEquals(1, server.delivered.size)
        assertEquals(1, db.outboxDao().all().size)
        assertEquals(WorkInfo.State.ENQUEUED, infos(OUTBOX_LATER).single { !it.state.isFinished }.state)
    }

    @Test fun needsAnyNetworkNotWifi() {
        scheduler.now()
        assertEquals(androidx.work.NetworkType.CONNECTED, infos(OUTBOX_NOW).single().constraints.requiredNetworkType)
    }

    @Test fun logHasNoContent() = runBlocking {
        val log = SyncLog(context)
        val results = ArrayDeque(
            listOf(SendResult.Sent, SendResult.Refused(OutboxReason.RECIPIENT), SendResult.Unclear, SendResult.Later(false), SendResult.NeedsLogin),
        )
        val logged = LoggedSender(Sender(server) { results.removeFirst() }, { AccountKind.IMAP }, log)
        val steps = object : SendSteps {
            override suspend fun remote(id: String?, ready: Boolean) = Unit
            override suspend fun handOver() = Unit
        }
        val mail = OutgoingMail("a", "<secret-id@example.test>", "me@example.test", listOf("secret@example.test"), emptyList(), File(base, "x"), emptyList(), {}, null, false)
        repeat(5) { logged.send(mail, "<secret-id@example.test>", steps) }

        val words = log.entries().map { it.result }
        assertEquals(listOf(SyncWord.SENT, SyncWord.SEND_REFUSED, SyncWord.SEND_UNCLEAR, SyncWord.SEND_LATER, SyncWord.SEND_REFUSED), words)
        assertTrue(words.all { it in SyncWord.all })
        assertFalse(log.csv().contains("example.test"))
        assertFalse(log.csv().contains("secret"))
    }
}
