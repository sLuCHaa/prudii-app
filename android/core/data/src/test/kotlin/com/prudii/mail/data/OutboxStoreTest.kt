package com.prudii.mail.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutboxStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "outbox-store.db"
    private lateinit var db: AppDatabase
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var draftsRoot: File
    private lateinit var drafts: DraftStore
    private lateinit var store: OutboxStore
    private var now = 1_000_000_000L
    @Volatile private var queryHook: ((String) -> Unit)? = null

    @Before fun setUp() = runBlocking {
        context.deleteDatabase(dbName)
        base = File(context.cacheDir, "outbox-test-${System.nanoTime()}")
        root = File(base, "outbox")
        draftsRoot = File(base, "drafts")
        db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> queryHook?.invoke(sql) }, Runnable::run).build()
        db.account("a")
        db.account("b")
        drafts = DraftStore(db, draftsRoot) { now }
        store = OutboxStore(db, root, draftsRoot, { now }, "me")
    }

    @After fun tearDown() { db.close(); base.deleteRecursively() }

    private fun other() = OutboxStore(db, root, draftsRoot, { now }, "other")

    private suspend fun draft(account: String = "a", subject: String = "Subject") = drafts.create(
        DraftEntity(
            accountId = account, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
            to = listOf(Recipient("x@example.test", "Ex Ample")), cc = listOf(Recipient("c@example.test")), bcc = emptyList(), subject = subject,
            text = "hello", quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
        ),
    )

    private suspend fun queued(account: String = "a", delay: Long = 0, text: String = "mail"): Long {
        val d = draft(account)
        return (store.queue(d, "m$d@example.test", delay) { it.writeText(text) } as QueueMail.Queued).id
    }

    /** A row in an exact state, as the runner would leave it. */
    private suspend fun row(
        state: OutboxState, handedOver: Boolean = false, owner: String? = null, account: String = "a", reason: OutboxReason? = null,
        checks: Int = 0, notBefore: Long = 0, remoteId: String? = null,
    ): Long {
        val d = draft(account)
        File(root, "s$d.eml").also { root.mkdirs() }.writeText("mail")
        return db.outboxDao().insert(
            OutboxEntity(
                accountId = account, draftId = d, messageId = "m$d@example.test", source = "s$d.eml", state = state, owner = owner, handedOver = handedOver,
                attempts = 2, checks = checks, notBefore = notBefore, reason = reason, remoteId = remoteId, remoteReady = false, filed = false,
                queuedAt = d, changedAt = now,
            ),
        )
    }

    private suspend fun get(id: Long) = db.outboxDao().byId(id)!!

    @Test fun claimedOnce() = runBlocking {
        val id = queued()
        val second = other()
        val results = (0 until 20).map { i -> async(Dispatchers.Default) { (if (i % 2 == 0) store else second).claimNext("a") } }.awaitAll()
        assertEquals(1, results.count { it != null })
        assertEquals(OutboxState.SENDING, get(id).state)
        val winner = results.first { it != null }!!
        assertEquals(get(id).owner, winner.owner)
    }

    @Test fun queuedOnce() = runBlocking {
        val d = draft()
        val results = (0 until 2).map { async(Dispatchers.Default) { store.queue(d, "one@example.test", 0) { it.writeText("x") } } }.awaitAll()
        assertEquals(1, results.count { it is QueueMail.Queued })
        assertEquals(1, results.count { it is QueueMail.AlreadyQueued })
        assertEquals(1, db.outboxDao().ofAccount("a").size)
        assertEquals(1, root.listFiles().orEmpty().size)
        // A second store (another process) cannot add a second row either.
        assertEquals(QueueMail.AlreadyQueued, other().queue(d, "two@example.test", 0) { it.writeText("x") })
        assertEquals(1, root.listFiles().orEmpty().size)
    }

    @Test fun undoOrSend() = runBlocking {
        repeat(200) {
            val id = queued()
            val undo = async(Dispatchers.Default) { store.backToDraft(id) }
            val claim = async(Dispatchers.Default) { store.claimNext("a") }
            val undone = undo.await()
            val claimed = claim.await()
            assertFalse("both succeeded in run $it", undone && claimed != null)
            assertTrue(undone || claimed != null)
            if (undone) assertNull(db.outboxDao().byId(id)) else {
                assertEquals(OutboxState.SENDING, get(id).state)
                store.failed(id, OutboxReason.REJECTED)
                assertTrue(store.discard(id))
            }
            drafts.openDrafts().first().forEach { d -> drafts.discard(d.draft.id) }
        }
    }

    @Test fun queueWritesFileAndRow() = runBlocking {
        val id = queued(delay = 10_000, text = "abc")
        val row = get(id)
        assertEquals(OutboxState.QUEUED, row.state)
        assertEquals(now + 10_000, row.notBefore)
        assertEquals("abc", File(root, row.source).readText())
        assertNull(store.claimNext("a"))
        now += 10_000
        assertEquals(id, store.claimNext("a")!!.id)
    }

    @Test fun queueDraftGone() = runBlocking {
        assertEquals(QueueMail.DraftGone, store.queue(999, "g@example.test", 0) { it.writeText("x") })
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun crashBefore() = runBlocking {
        val id = row(OutboxState.SENDING, owner = "dead")
        val mine = row(OutboxState.SENDING, owner = "me")
        store.recover()
        assertEquals(OutboxState.QUEUED, get(id).state)
        assertNull(get(id).owner)
        assertEquals(OutboxState.SENDING, get(mine).state)
    }

    @Test fun crashAfter() = runBlocking {
        val id = row(OutboxState.SENDING, owner = "dead", handedOver = true)
        val mine = row(OutboxState.SENDING, owner = "me", handedOver = true)
        store.recover()
        assertEquals(OutboxState.UNCERTAIN, get(id).state)
        assertTrue(get(id).handedOver)
        assertEquals(OutboxState.SENDING, get(mine).state)
    }

    @Test fun neverBackByItself() = runBlocking {
        for (state in OutboxState.entries) for (reason in listOf<OutboxReason?>(null, OutboxReason.LOGIN)) {
            val owner = if (state == OutboxState.SENDING) "me" else null
            val calls = mapOf<String, suspend (Long) -> Unit>(
                "claimNext" to { store.claimNext("a") }, "setRemote" to { store.setRemote(it, "r2", true) }, "handOver" to { store.handOver(it) },
                "sent" to { store.sent(it, true) }, "unclear" to { store.unclear(it, true) }, "failed" to { store.failed(it, OutboxReason.LOGIN) },
                "loginRefused" to { store.loginRefused("a") }, "loginBack" to { store.loginBack("a") }, "clearHandOver" to { store.clearHandOver(it) },
                "arrived" to { store.arrived(it) }, "checked" to { store.checked(it, 0, true) }, "copyLater" to { store.copyLater(it, 0) },
                "copyFailed" to { store.copyFailed(it) }, "retryCopy" to { store.retryCopy(it) }, "filed" to { store.filed(it) },
                "recover" to { store.recover() }, "recoverOther" to { other().recover() }, "backToDraft" to { store.backToDraft(it) },
                "discard" to { store.discard(it) }, "otherHandOver" to { other().handOver(it) }, "otherLater" to { other().later(it, 0, null, true) },
                "sentFromUncertain" to { store.sentFromUncertain(it, true) }, "unclearAgain" to { store.unclear(it, false) },
                "otherFailed" to { other().failed(it, OutboxReason.LOGIN) }, "otherSent" to { other().sent(it, false) },
            )
            for ((name, call) in calls) {
                val id = row(state, handedOver = true, owner = owner, reason = reason, remoteId = "r")
                try { call(id) } catch (e: IllegalStateException) { /* handOver of a row that is not ours */ }
                val after = db.outboxDao().byId(id) ?: continue
                if (state == OutboxState.QUEUED) assertTrue("$name cleared handedOver", after.handedOver || after.state != OutboxState.QUEUED)
                else assertNotEquals("$name moved $state/$reason to QUEUED", OutboxState.QUEUED, after.state)
            }
        }
    }

    @Test fun laterOnlyOwnSending() = runBlocking {
        val mine = row(OutboxState.SENDING, owner = "me", handedOver = true)
        val theirs = row(OutboxState.SENDING, owner = "other", handedOver = true)
        val uncertain = row(OutboxState.UNCERTAIN, handedOver = true)
        store.later(theirs, 5, null, true)
        store.later(uncertain, 5, null, true)
        assertEquals(OutboxState.SENDING, get(theirs).state)
        assertEquals(OutboxState.UNCERTAIN, get(uncertain).state)
        store.later(mine, now + 5, OutboxReason.NO_SERVER, true)
        val after = get(mine)
        assertEquals(OutboxState.QUEUED, after.state)
        assertFalse(after.handedOver)
        assertNull(after.owner)
        assertEquals(3, after.attempts)
        assertEquals(OutboxReason.NO_SERVER, after.reason)
    }

    @Test fun loginBothWays() = runBlocking {
        val waiting = row(OutboxState.QUEUED)
        val own = row(OutboxState.SENDING, owner = "me")
        val handed = row(OutboxState.QUEUED, handedOver = true)
        val otherAccount = row(OutboxState.QUEUED, account = "b")
        store.loginRefused("a")
        assertEquals(OutboxState.FAILED to OutboxReason.LOGIN, get(waiting).let { it.state to it.reason })
        assertEquals(OutboxState.FAILED to OutboxReason.LOGIN, get(own).let { it.state to it.reason })
        assertEquals(OutboxState.UNCERTAIN, get(handed).state)
        assertEquals(OutboxState.QUEUED, get(otherAccount).state)
        store.loginBack("a")
        assertEquals(OutboxState.QUEUED, get(waiting).state)
        assertNull(get(waiting).reason)
        assertEquals(OutboxState.QUEUED, get(own).state)
        assertEquals(OutboxState.UNCERTAIN, get(handed).state)
        assertEquals(OutboxState.QUEUED, get(otherAccount).state)
    }

    @Test fun loginKeepsHandedOverSafe() = runBlocking {
        val own = row(OutboxState.SENDING, owner = "me", handedOver = true)
        store.loginRefused("a")
        assertEquals(OutboxState.UNCERTAIN, get(own).state)
        store.loginBack("a")
        assertEquals(OutboxState.UNCERTAIN, get(own).state)
    }

    @Test fun clockSetBack() = runBlocking {
        val far = row(OutboxState.QUEUED, notBefore = now + 3 * 3600_000L)
        assertEquals(far, store.claimNext("a")!!.id)
        val near = row(OutboxState.QUEUED, notBefore = now + 30 * 60_000L)
        assertNull(store.claimNext("a"))
        assertEquals(OutboxState.QUEUED, get(near).state)
    }

    @Test fun claimsOldestDue() = runBlocking {
        val first = row(OutboxState.QUEUED)
        val second = row(OutboxState.QUEUED)
        assertEquals(first, store.claimNext("a")!!.id)
        assertEquals(second, store.claimNext("a")!!.id)
        assertNull(store.claimNext("a"))
    }

    @Test fun halfFile() = runBlocking {
        val d = draft()
        val result = store.queue(d, "h@example.test", 0) { it.writeText("part"); throw IOException("No space left on device") }
        assertEquals(QueueMail.NoSpace, result)
        assertNull(db.outboxDao().byDraft(d))
        assertTrue(root.listFiles().orEmpty().isEmpty())
        val stored = db.draftDao().byId(d)!!
        assertTrue(drafts.save(stored.copy(subject = "still editable")))
    }

    @Test fun filedCleans() = runBlocking {
        val id = queued()
        val draftId = get(id).draftId
        drafts.addFile(draftId, "a.pdf", "application/pdf") { it.write(ByteArray(5)) }
        val source = get(id).source
        store.claimNext("a")
        store.sent(id, false)
        store.filed(id)
        assertNull(db.outboxDao().byId(id))
        assertFalse(File(root, source).exists())
        assertNull(db.draftDao().byId(draftId))
        assertTrue(db.draftDao().files(draftId).isEmpty())
        assertFalse(File(draftsRoot, draftId.toString()).exists())
    }

    @Test fun filedOnlyWhenSent() = runBlocking {
        val id = queued()
        store.filed(id)
        assertNotNull(db.outboxDao().byId(id))
    }

    @Test fun outlookDraftRemembered() = runBlocking {
        val id = row(OutboxState.QUEUED, remoteId = "remote-1")
        val draftId = get(id).draftId
        assertTrue(store.backToDraft(id))
        assertEquals(listOf("remote-1"), db.outboxDao().cleanups("a").map { it.remoteId })
        assertNull(db.outboxDao().byId(id))
        assertNotNull(db.draftDao().byId(draftId))
        val second = row(OutboxState.FAILED, remoteId = "remote-2")
        assertTrue(store.discard(second))
        assertEquals(setOf("remote-1", "remote-2"), db.outboxDao().cleanups("a").map { it.remoteId }.toSet())
    }

    @Test fun backToDraftRules() = runBlocking {
        val handed = row(OutboxState.QUEUED, handedOver = true)
        val sending = row(OutboxState.SENDING, owner = "me")
        val uncertain = row(OutboxState.UNCERTAIN, handedOver = true)
        val failed = row(OutboxState.FAILED)
        assertFalse(store.backToDraft(handed))
        assertFalse(store.backToDraft(sending))
        assertFalse(store.backToDraft(uncertain))
        assertTrue(store.backToDraft(failed))
        val source = get(handed).source
        assertTrue(File(root, source).exists())
    }

    @Test fun discardRules() = runBlocking {
        val sending = row(OutboxState.SENDING, owner = "me")
        val sentRow = row(OutboxState.SENT)
        assertFalse(store.discard(sending))
        assertFalse(store.discard(sentRow))
        for (state in listOf(OutboxState.QUEUED, OutboxState.FAILED, OutboxState.UNCERTAIN)) {
            val id = row(state)
            val row = get(id)
            assertTrue(store.discard(id))
            assertNull(db.outboxDao().byId(id))
            assertNull(db.draftDao().byId(row.draftId))
            assertFalse(File(root, row.source).exists())
        }
    }

    @Test fun stateChangesNeedOwner() = runBlocking {
        val id = row(OutboxState.SENDING, owner = "other")
        store.setRemote(id, "r", true)
        store.sent(id, true)
        store.unclear(id, true)
        store.failed(id, OutboxReason.REJECTED)
        store.clearHandOver(id)
        assertEquals(OutboxState.SENDING, get(id).state)
        assertNull(get(id).remoteId)
        try { store.handOver(id); throw AssertionError("must throw") } catch (e: IllegalStateException) { }
        assertFalse(get(id).handedOver)
        other().handOver(id)
        assertTrue(get(id).handedOver)
    }

    @Test fun sendingFlow() = runBlocking {
        val id = queued()
        val row = store.claimNext("a")!!
        assertEquals(id, row.id)
        assertTrue(store.isSending())
        store.setRemote(id, "r", true)
        assertEquals("r" to true, get(id).let { it.remoteId to it.remoteReady })
        store.setRemote(id, null, true)
        assertEquals(null to false, get(id).let { it.remoteId to it.remoteReady })
        store.handOver(id)
        store.sent(id, false)
        val sent = get(id)
        assertEquals(OutboxState.SENT, sent.state)
        assertEquals(0, sent.attempts)
        assertFalse(store.isSending())
    }

    @Test fun unclearAndAsks() = runBlocking {
        val id = row(OutboxState.SENDING, owner = "me", handedOver = true)
        store.unclear(id, true)
        var item = store.all().first().single { it.mail.id == id }
        assertEquals(OutboxState.UNCERTAIN, item.mail.state)
        assertEquals(0, item.mail.checks)
        assertFalse(item.asks(now))
        assertTrue(item.asks(now + 15 * 60_000L))
        store.checked(id, now + 1000, true)
        store.checked(id, now + 1000, false)
        assertEquals(1, get(id).checks)
        store.checked(id, now + 1000, true)
        store.checked(id, now + 1000, true)
        store.checked(id, now + 1000, true)
        assertEquals(MAX_CHECKS, get(id).checks)
        item = store.all().first().single { it.mail.id == id }
        assertTrue(item.asks(now))
        val cannot = row(OutboxState.SENDING, owner = "me", handedOver = true)
        store.unclear(cannot, false)
        assertEquals(MAX_CHECKS, get(cannot).checks)
    }

    @Test fun resendAndArrived() = runBlocking {
        val u = row(OutboxState.UNCERTAIN, handedOver = true, checks = 3)
        assertTrue(store.resend(u))
        get(u).let {
            assertEquals(OutboxState.QUEUED, it.state)
            assertTrue(it.handedOver)
            assertEquals(0, it.attempts)
            assertEquals(0, it.checks)
        }
        assertFalse(store.resend(u))
        val a = row(OutboxState.UNCERTAIN, handedOver = true)
        assertTrue(store.arrived(a))
        get(a).let {
            assertEquals(OutboxState.SENT, it.state)
            assertEquals(0, it.attempts)
            assertFalse(it.filed)
        }
        assertFalse(store.arrived(a))
        // After resend the run looks, finds nothing and clears the mark.
        assertEquals(u, store.claimNext("a")!!.id)
        store.clearHandOver(u)
        assertFalse(get(u).handedOver)
    }

    @Test fun copySteps() = runBlocking {
        val id = row(OutboxState.SENT)
        store.copyLater(id, now + 5)
        assertEquals(now + 5, get(id).notBefore)
        store.copyFailed(id)
        assertEquals(OutboxState.SENT to OutboxReason.COPY, get(id).let { it.state to it.reason })
        store.retryCopy(id)
        assertEquals(OutboxState.SENT to null, get(id).let { it.state to it.reason })
    }

    @Test fun nextWorkSkipsWaitingForUser() = runBlocking {
        assertNull(store.nextWork())
        row(OutboxState.FAILED)
        row(OutboxState.SENDING, owner = "me")
        row(OutboxState.UNCERTAIN, handedOver = true, checks = MAX_CHECKS)
        row(OutboxState.SENT, reason = OutboxReason.COPY)
        assertNull(store.nextWork())
        row(OutboxState.QUEUED, notBefore = now + 500)
        row(OutboxState.SENT, notBefore = now + 200)
        row(OutboxState.QUEUED, notBefore = now + 3 * 3600_000L)
        assertEquals(now, store.nextWork())
    }

    @Test fun nextWorkEarliest() = runBlocking {
        row(OutboxState.QUEUED, notBefore = now + 50_000)
        row(OutboxState.UNCERTAIN, handedOver = true, notBefore = now + 20_000)
        assertEquals(now + 20_000, store.nextWork())
    }

    @Test fun firstLookWaitsTenSeconds() = runBlocking {
        row(OutboxState.UNCERTAIN, handedOver = true, notBefore = now)
        assertEquals(now + 10_000, store.nextWork())
        assertTrue(store.dueChecks("a").isEmpty())
        now += 10_000
        assertEquals(1, store.dueChecks("a").size)
    }

    @Test fun allListsItems() = runBlocking {
        val id = queued(text = "12345")
        val item = store.all().first().single()
        assertEquals(id, item.mail.id)
        assertEquals("Subject", item.subject)
        assertEquals(2, item.recipients.size)
        assertEquals(5L, item.bytes)
        assertEquals("OutboxItem(redacted)", item.toString())
    }

    @Test fun sweepRemovesStrayFiles() = runBlocking {
        val id = queued()
        root.mkdirs()
        val old = File(root, "stray.eml").also { it.writeText("x"); it.setLastModified(now - 2 * 3600_000L) }
        val fresh = File(root, "fresh.eml.part").also { it.writeText("x"); it.setLastModified(now) }
        store.sweep()
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertTrue(File(root, get(id).source).exists())
    }

    @Test fun cancelAfterQueueCommit() = runBlocking {
        val d = draft()
        lateinit var job: Job
        queryHook = { sql -> if (sql.contains("INTO `outbox`")) job.cancel() }
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { store.queue(d, "c@example.test", 0) { it.writeText("x") } }
        job.start()
        job.join()
        queryHook = null
        val row = db.outboxDao().byDraft(d)
        assertNotNull(row)
        assertTrue(File(root, row!!.source).exists())
        assertEquals(1, root.listFiles().orEmpty().size)
    }

    @Test fun cancelAfterClaim() = runBlocking {
        val id = row(OutboxState.QUEUED, handedOver = true)
        lateinit var job: Job
        queryHook = { sql -> if (sql.contains("SET state = 'SENDING'")) job.cancel() }
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { store.claimNext("a") }
        job.start()
        job.join()
        queryHook = null
        get(id).let {
            assertEquals(OutboxState.QUEUED, it.state)
            assertNull(it.owner)
            assertTrue(it.handedOver)
        }
        assertEquals(id, store.claimNext("a")!!.id)
    }

    @Test fun sentFromUncertain() = runBlocking {
        val u = row(OutboxState.UNCERTAIN, handedOver = true)
        store.sentFromUncertain(u, true)
        get(u).let {
            assertEquals(OutboxState.SENT, it.state)
            assertTrue(it.filed)
            assertEquals(0, it.attempts)
            assertTrue(it.handedOver)
        }
        val q = row(OutboxState.QUEUED)
        val f = row(OutboxState.FAILED)
        store.sentFromUncertain(q, true)
        store.sentFromUncertain(f, true)
        assertEquals(OutboxState.QUEUED, get(q).state)
        assertEquals(OutboxState.FAILED, get(f).state)
    }

    @Test fun unclearOnUncertain() = runBlocking {
        val u = row(OutboxState.UNCERTAIN, handedOver = true, reason = OutboxReason.NO_ANSWER)
        val before = get(u)
        store.unclear(u, true)
        assertEquals(before.checks, get(u).checks)
        store.unclear(u, false)
        get(u).let {
            assertEquals(OutboxState.UNCERTAIN, it.state)
            assertEquals(MAX_CHECKS, it.checks)
            assertTrue(it.handedOver)
            assertEquals(before.changedAt, it.changedAt)
        }
    }

    @Test fun unclearClearsReason() = runBlocking {
        val id = row(OutboxState.SENDING, owner = "me", handedOver = true, reason = OutboxReason.NO_SERVER)
        store.unclear(id, true)
        assertNull(get(id).reason)
    }

    @Test fun copyAttempts() = runBlocking {
        val id = row(OutboxState.SENT)
        val start = get(id).attempts
        store.copyLater(id, now + 5)
        assertEquals(start + 1, get(id).attempts)
        store.copyFailed(id)
        store.retryCopy(id)
        assertEquals(0, get(id).attempts)
    }
}
