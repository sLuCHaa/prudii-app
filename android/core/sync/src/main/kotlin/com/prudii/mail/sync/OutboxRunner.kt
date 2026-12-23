package com.prudii.mail.sync

import com.prudii.mail.data.OutboxStore
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.mail.send.Filed
import com.prudii.mail.mail.send.Lookup
import com.prudii.mail.mail.send.MailSender
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.SendResult
import com.prudii.mail.mail.send.SendSteps
import com.prudii.mail.mail.send.SentBox
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

val RETRY_STEPS = listOf(1, 5, 15, 30, 60)      // minutes, then always 60
val CHECK_STEPS = listOf(10, 60, 300)           // seconds
const val MAX_SEND_ATTEMPTS = 10
const val MAX_SLOW_ATTEMPTS = 3

/** How long deleting an account waits for a running send before it cancels it. */
const val SEND_WAIT_MILLIS = 30_000L
const val ATTEMPT_LIMIT_MILLIS = 8 * 60_000L     // until handOver

private const val MINUTE = 60_000L
private const val SECOND = 1_000L
private const val MAX_RETRY_MILLIS = 60 * MINUTE
private const val RUNNING = 0
private const val HANDED = 1
private const val TIMED_OUT = 2

/** One at a time per account in the whole process, whichever runner holds it. */
private val accountLocks = ConcurrentHashMap<String, Mutex>()

/**
 * Sends what waits in the outbox. Every result is written by the [OutboxStore], whose changes name the state they expect, so
 * two runs or two processes never both win. In doubt nothing is sent twice: a mail that was handed over is looked for, never
 * simply sent again, unless the user asked for it. Nothing here logs or throws with addresses, subjects or texts.
 */
class OutboxRunner(
    private val store: OutboxStore,
    private val sender: (accountId: String) -> MailSender?,
    private val sentBox: (accountId: String) -> SentBox?,
    private val mail: suspend (OutboxEntity) -> OutgoingMail?,
    private val cleanup: suspend () -> Unit,
    private val needsLogin: (accountId: String) -> Boolean,
    private val clock: () -> Long,
    /** The time limit of an attempt up to handOver. */
    private val attemptLimitMillis: Long = ATTEMPT_LIMIT_MILLIS,
) {
    private val recoverLock = Mutex()

    /** The run of each account that is working now, so that deleting the account can wait for it or cancel it. */
    private val running = ConcurrentHashMap<String, Deferred<Unit>>()

    /** Accounts that are going away: nothing more is claimed for them in this process. */
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var recovered = false

    /** Until nothing is due. Returns when to run again, null: never. */
    suspend fun run(): Long? {
        recoverOnce()
        val skipped = AtomicBoolean(false)
        coroutineScope {
            store.accountsWithWork().map { id ->
                async {
                    try {
                        if (id !in stopped) accountLocks.getOrPut(id) { Mutex() }.withLock { guardedAccount(id, skipped) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // One account's trouble must not stop the others; it is tried again later.
                        skipped.set(true)
                    }
                }
            }.awaitAll()
        }
        try {
            cleanup()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stays in outbox_cleanup and is tried again by the next run.
        }
        val next = store.nextWork(skip = stopped.toSet()) ?: return null
        val now = clock()
        // Work that waits for a login or failed must not make the caller run in a loop.
        return if (skipped.get() && next <= now) now + MINUTE else next
    }

    /**
     * The work of one account as a job of its own, so that [stop] can end it without ending the run of the others. The job is
     * registered before it starts: either [stop] finds it, or the job finds the account stopped. It leaves the map only when it
     * has settled, whatever happens to the run that waits for it.
     */
    private suspend fun guardedAccount(id: String, skipped: AtomicBoolean) = supervisorScope {
        val work = async(start = CoroutineStart.LAZY) { account(id, skipped) }
        running[id] = work
        work.invokeOnCompletion { running.remove(id, work) }
        work.start()
        try {
            work.await()
        } catch (e: CancellationException) {
            // Stopped from outside by [stop]: the run goes on. A cancel of the run itself goes on up.
            currentCoroutineContext().ensureActive()
        }
    }

    /**
     * The account is going away. Nothing new is claimed for it. A send that is running gets [waitMillis] to end; after that
     * it is cancelled (a mail that was handed over is then UNCERTAIN, any other goes back to the queue), and this waits for
     * the row to be settled. Nothing here takes a row out of the database; the caller does that.
     */
    suspend fun stop(accountId: String, waitMillis: Long = SEND_WAIT_MILLIS) {
        stopped += accountId
        val job = running[accountId] ?: return
        if (withTimeoutOrNull(waitMillis) { job.join() } == null) {
            job.cancel()
            withContext(NonCancellable) { job.join() }
        }
    }

    /** The account stays after all (its deletion failed): it is sent for again. */
    fun resume(accountId: String) {
        stopped -= accountId
    }

    private suspend fun recoverOnce() = recoverLock.withLock {
        if (!recovered) {
            store.recover()
            recovered = true
        }
    }

    private suspend fun account(accountId: String, skipped: AtomicBoolean) {
        if (needsLogin(accountId)) {
            withContext(NonCancellable) { store.loginRefused(accountId) }
            skipped.set(true)
            return
        }
        while (accountId !in stopped) {
            val row = store.claimNext(accountId) ?: break
            if (!attempt(accountId, row)) break
        }
        if (accountId in stopped) return
        looks(accountId)
        copies(accountId)
    }

    /**
     * False: nothing more to do for this account in this run. Whatever happens after the claim, the row is not left in SENDING:
     * a mail that is handed over becomes UNCERTAIN, any other goes back to QUEUED.
     */
    private suspend fun attempt(accountId: String, row: OutboxEntity): Boolean {
        val handed = AtomicBoolean(row.handedOver)
        val known = AtomicReference<SendResult?>(null)
        var canLook = false
        try {
            val box = sentBox(accountId)
            canLook = box?.canLook ?: false
            return attemptClaimed(accountId, row, box, canLook, handed, known)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val result = known.get()
                when {
                    // The sender finished before the cancel arrived: keep what it knew.
                    result != null -> settle(accountId, row, result, canLook)
                    handed.get() -> store.unclear(row.id, canLook)
                    else -> store.later(row.id, clock(), null, countAttempt = false)
                }
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                val result = known.get()
                when {
                    result != null -> settle(accountId, row, result, canLook)
                    handed.get() -> store.unclear(row.id, canLook)
                    else -> retry(row)
                }
            }
            return true
        }
    }

    private suspend fun attemptClaimed(
        accountId: String, row: OutboxEntity, box: SentBox?, canLook: Boolean, handed: AtomicBoolean, known: AtomicReference<SendResult?>,
    ): Boolean {
        val outgoing = mail(row)
        val mailSender = sender(accountId)
        if (outgoing == null || mailSender == null) {
            withContext(NonCancellable) {
                if (row.handedOver) store.unclear(row.id, canLook = false)
                else store.failed(row.id, if (outgoing == null) OutboxReason.REJECTED else OutboxReason.NO_SERVER)
            }
            return true
        }
        if (row.handedOver) {
            if (box == null) {
                withContext(NonCancellable) { store.unclear(row.id, canLook = false) }
                return true
            }
            if (canLook) {
                when (lookup(box, outgoing)) {
                    Lookup.FOUND -> { withContext(NonCancellable) { store.sent(row.id, filed = true) }; return true }
                    Lookup.UNKNOWN -> { withContext(NonCancellable) { store.unclear(row.id, canLook = true) }; return true }
                    Lookup.MISSING -> Unit
                }
            }
            // The user asked to send it again and it is not there.
            withContext(NonCancellable) { store.clearHandOver(row.id) }
            handed.set(false)
        }
        val result: SendResult? = sendWithLimit(mailSender, outgoing, row, handed, known)
        return withContext(NonCancellable) { settle(accountId, row, result, canLook) }
    }

    private suspend fun settle(accountId: String, row: OutboxEntity, result: SendResult?, canLook: Boolean): Boolean {
        val attempts = row.attempts + 1
        when (result) {
            null -> {
                if (attempts >= MAX_SLOW_ATTEMPTS) store.failed(row.id, OutboxReason.TOO_SLOW)
                else later(row, null, true, OutboxReason.TOO_SLOW)
            }
            SendResult.Sent -> store.sent(row.id, filed = false)
            SendResult.Unclear -> store.unclear(row.id, canLook)
            is SendResult.Refused -> store.failed(row.id, result.reason)
            SendResult.NeedsLogin -> { store.loginRefused(accountId); return false }
            is SendResult.Later -> when {
                result.offline -> {
                    later(row, result.notBefore ?: (clock() + MINUTE), false, null)
                    return false
                }
                attempts >= MAX_SEND_ATTEMPTS -> store.failed(row.id, OutboxReason.NO_ANSWER)
                else -> later(row, result.notBefore, true, null)
            }
        }
        return true
    }

    /** Back to the queue after a trouble that is not the server's answer; counted, so it cannot go on for ever. */
    private suspend fun retry(row: OutboxEntity) {
        if (row.attempts + 1 >= MAX_SEND_ATTEMPTS) store.failed(row.id, OutboxReason.NO_ANSWER) else later(row, null, true, null)
    }

    /** [notBefore] is capped: a long Retry-After must not fall outside the store's wait limit and count as due. */
    private suspend fun later(row: OutboxEntity, notBefore: Long?, count: Boolean, reason: OutboxReason?) {
        val now = clock()
        val step = RETRY_STEPS[minOf(row.attempts, RETRY_STEPS.lastIndex)]
        store.later(row.id, minOf(notBefore ?: (now + step * MINUTE), now + MAX_RETRY_MILLIS), reason, count)
    }

    /** The limit counts only until handOver. Null: it ran out first. One state decides: running, handed over or timed out. */
    private suspend fun sendWithLimit(
        mailSender: MailSender, outgoing: OutgoingMail, row: OutboxEntity, handed: AtomicBoolean, known: AtomicReference<SendResult?>,
    ): SendResult? = coroutineScope {
        val state = AtomicInteger(RUNNING)
        lateinit var timer: kotlinx.coroutines.Job
        val steps = object : SendSteps {
            override suspend fun remote(id: String?, ready: Boolean) {
                withContext(NonCancellable) { store.setRemote(row.id, id, ready) }
            }

            override suspend fun handOver() {
                if (!state.compareAndSet(RUNNING, HANDED) && state.get() == TIMED_OUT) throw CancellationException("too slow")
                handed.set(true)
                timer.cancel()
                withContext(NonCancellable) { store.handOver(row.id) }
            }
        }
        val job = async(start = CoroutineStart.LAZY) {
            mailSender.send(outgoing, outgoing.messageId, steps).also { known.set(it) }
        }
        timer = launch {
            delay(attemptLimitMillis)
            if (state.compareAndSet(RUNNING, TIMED_OUT)) job.cancel()
        }
        job.start()
        try {
            job.await()
        } catch (e: CancellationException) {
            if (state.get() == TIMED_OUT) null else throw e
        } finally {
            timer.cancel()
        }
    }

    private suspend fun lookup(box: SentBox, outgoing: OutgoingMail): Lookup = try {
        box.find(outgoing)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Lookup.UNKNOWN
    }

    /** UNCERTAIN rows with fewer than MAX_CHECKS looks. */
    private suspend fun looks(accountId: String) {
        for (row in store.dueChecks(accountId)) {
            val box = sentBox(accountId)
            if (box == null || !box.canLook) {
                store.unclear(row.id, canLook = false)
                continue
            }
            // The wait before the first look is the first step (counted from the doubt); then each look waits for the next step.
            fun at(counted: Boolean) = clock() + CHECK_STEPS[minOf(row.checks + if (counted) 1 else 0, CHECK_STEPS.lastIndex)] * SECOND
            val outgoing = mail(row)
            if (outgoing == null) {
                store.checked(row.id, at(false), count = false)
                continue
            }
            when (lookup(box, outgoing)) {
                Lookup.FOUND -> store.sentFromUncertain(row.id, filed = true)
                Lookup.MISSING -> store.checked(row.id, at(true), count = true)
                Lookup.UNKNOWN -> store.checked(row.id, at(false), count = false)
            }
        }
    }

    /** SENT rows: file the copy. */
    private suspend fun copies(accountId: String) {
        for (row in store.dueCopies(accountId)) {
            if (row.filed) {
                store.filed(row.id)
                continue
            }
            val box = sentBox(accountId)
            val outgoing = mail(row)
            if (box == null || outgoing == null) {
                store.copyFailed(row.id)
                continue
            }
            val result = try {
                box.file(outgoing)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Filed.LATER
            }
            when (result) {
                Filed.DONE -> store.filed(row.id)
                Filed.NO_FOLDER -> store.copyFailed(row.id)
                Filed.LATER ->
                    if (row.attempts + 1 >= MAX_SEND_ATTEMPTS) {
                        store.copyFailed(row.id)
                    } else {
                        store.copyLater(row.id, clock() + RETRY_STEPS[minOf(row.attempts, RETRY_STEPS.lastIndex)] * MINUTE)
                    }
            }
        }
    }
}
