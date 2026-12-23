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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

val RETRY_STEPS = listOf(1, 5, 15, 30, 60)      // minutes, then always 60
val CHECK_STEPS = listOf(10, 60, 300)           // seconds
const val MAX_SEND_ATTEMPTS = 10
const val MAX_SLOW_ATTEMPTS = 3
const val ATTEMPT_LIMIT_MILLIS = 8 * 60_000L     // until handOver

private const val MINUTE = 60_000L
private const val SECOND = 1_000L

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
    @Volatile private var recovered = false

    /** Until nothing is due. Returns when to run again, null: never. */
    suspend fun run(): Long? {
        recoverOnce()
        val skipped = AtomicBoolean(false)
        coroutineScope {
            store.accountsWithWork().map { account -> async { account(account, skipped) } }.awaitAll()
        }
        try {
            cleanup()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stays in outbox_cleanup and is tried again by the next run.
        }
        val next = store.nextWork() ?: return null
        val now = clock()
        // Work that waits for a login must not make the caller run in a loop.
        return if (skipped.get() && next <= now) now + MINUTE else next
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
        while (true) {
            val row = store.claimNext(accountId) ?: break
            if (!attempt(accountId, row)) break
        }
        looks(accountId)
        copies(accountId)
    }

    /** False: nothing more to do for this account in this run. */
    private suspend fun attempt(accountId: String, row: OutboxEntity): Boolean {
        val box = sentBox(accountId)
        val canLook = box?.canLook ?: false
        val outgoing = mail(row)
        val mailSender = sender(accountId)
        if (outgoing == null || mailSender == null) {
            withContext(NonCancellable) {
                if (row.handedOver) store.unclear(row.id, canLook = false)
                else store.failed(row.id, if (outgoing == null) OutboxReason.REJECTED else OutboxReason.NO_SERVER)
            }
            return true
        }
        var handed = row.handedOver
        if (handed) {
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
            handed = false
        }
        val handedNow = AtomicBoolean(handed)
        val timedOut = AtomicBoolean(false)
        val result: SendResult? = try {
            sendWithLimit(mailSender, outgoing, row, handedNow, timedOut)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (handedNow.get()) store.unclear(row.id, canLook) else store.later(row.id, clock(), null, countAttempt = false)
            }
            throw e
        } catch (e: Exception) {
            // A sender must not throw. Unknown how far it got: before handOver nothing went out.
            withContext(NonCancellable) {
                if (handedNow.get()) store.unclear(row.id, canLook) else later(row, null, true, null)
            }
            return true
        }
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
                    store.later(row.id, result.notBefore ?: (clock() + MINUTE), null, countAttempt = false)
                    return false
                }
                attempts >= MAX_SEND_ATTEMPTS -> store.failed(row.id, OutboxReason.NO_ANSWER)
                else -> later(row, result.notBefore, true, null)
            }
        }
        return true
    }

    private suspend fun later(row: OutboxEntity, notBefore: Long?, count: Boolean, reason: OutboxReason?) {
        val step = RETRY_STEPS[minOf(row.attempts, RETRY_STEPS.lastIndex)]
        store.later(row.id, notBefore ?: (clock() + step * MINUTE), reason, count)
    }

    /**
     * The limit counts only until handOver. Null: it ran out first.
     */
    private suspend fun sendWithLimit(
        mailSender: MailSender, outgoing: OutgoingMail, row: OutboxEntity, handed: AtomicBoolean, timedOut: AtomicBoolean,
    ): SendResult? = coroutineScope {
        lateinit var timer: kotlinx.coroutines.Job
        val steps = object : SendSteps {
            override suspend fun remote(id: String?, ready: Boolean) {
                withContext(NonCancellable) { store.setRemote(row.id, id, ready) }
            }

            override suspend fun handOver() {
                if (timedOut.get()) throw CancellationException("too slow")
                handed.set(true)
                timer.cancel()
                withContext(NonCancellable) { store.handOver(row.id) }
            }
        }
        val job = async(start = CoroutineStart.LAZY) { mailSender.send(outgoing, outgoing.messageId, steps) }
        timer = launch {
            delay(attemptLimitMillis)
            if (!handed.get()) {
                timedOut.set(true)
                job.cancel()
            }
        }
        job.start()
        try {
            job.await()
        } catch (e: CancellationException) {
            if (timedOut.get() && !handed.get()) null else throw e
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
            val outgoing = mail(row)
            val at = clock() + CHECK_STEPS[minOf(row.checks, CHECK_STEPS.lastIndex)] * SECOND
            if (outgoing == null) {
                store.checked(row.id, at, count = false)
                continue
            }
            when (lookup(box, outgoing)) {
                Lookup.FOUND -> store.sentFromUncertain(row.id, filed = true)
                Lookup.MISSING -> store.checked(row.id, at, count = true)
                Lookup.UNKNOWN -> store.checked(row.id, at, count = false)
            }
        }
        // A look can turn a row into SENT: its copy is done in the same run.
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
