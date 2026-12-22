package com.prudii.mail.sync

import android.content.Context
import android.util.Log
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val TAG = "PrudiiSync"

/** Upper limit for one run, whatever started it. */
internal const val RUN_LIMIT_MILLIS = 90_000L

/** Periodic jobs drift; an account skipped as barely too early would wait a whole period. */
private const val WATCHDOG_TOLERANCE_MILLIS = 5 * 60_000L

/** Cancels a run that used up its time. */
internal class RunTimeLimit : CancellationException("time limit")

/** The only way to fetch accounts. Never runs twice at once in this process. */
class SyncRunner internal constructor(
    private val context: Context,
    private val accounts: AccountStore,
    private val syncer: MailSyncer,
    private val scheduler: SyncScheduler,
    private val pauses: SyncPauseStore,
    private val log: SyncLog,
    private val clock: () -> Long,
) {
    private val lock = Mutex()

    /**
     * Fetches all due accounts in parallel. Waits for a run in progress and then looks again
     * for what is due. [trigger] is one of [SyncTrigger].
     */
    suspend fun runDue(trigger: String): Map<String, SyncResult> = lock.withLock {
        val due = scheduler.rescheduleBeforeSync(toleranceFor(trigger))
        if (due.isEmpty()) return emptyMap()
        val startedAt = clock()
        val results = coroutineScope {
            due.map { account -> async { account.id to attempt(account, trigger) } }.awaitAll().toMap()
        }
        scheduler.rescheduleAfterSync(due.associate { it.id to startedAt })
        results
    }

    /** Arms the alarm at once, even while another run holds the lock. */
    internal suspend fun repairAlarm(trigger: String) {
        scheduler.rescheduleBeforeSync(toleranceFor(trigger))
    }

    private suspend fun attempt(account: DueAccount, trigger: String): SyncResult {
        val startedAt = clock()
        val conditions = context.deviceConditions()
        fun logResult(result: String) = log.add(
            SyncLogEntry(
                kind = account.kind,
                plannedAt = account.plannedAt,
                startedAt = startedAt,
                endedAt = clock(),
                trigger = trigger,
                doze = conditions.doze,
                bucket = conditions.bucket,
                network = conditions.network,
                result = result,
            ),
        )

        val loginVersion = pauses.loginVersion(account.id)
        val result = try {
            accounts.markRun(account.id, startedAt)
            syncer.sync(account.id).also { remember(account.id, it, loginVersion) }
        } catch (e: CancellationException) {
            // A timeout inside the syncer is its own failure and must not cancel the others.
            val ownTimeout = e is TimeoutCancellationException && currentCoroutineContext().isActive
            if (!ownTimeout) {
                val outOfTime = e is TimeoutCancellationException || e is RunTimeLimit
                logResult(if (outOfTime) SyncWord.TIMEOUT else SyncWord.CANCELLED)
                throw e
            }
            SyncResult.Failed
        } catch (e: Exception) {
            // Only the type: messages may contain addresses or server replies.
            Log.w(TAG, "Sync failed: ${e.javaClass.simpleName}")
            SyncResult.Failed
        }
        logResult(result.word())
        return result
    }

    private fun remember(accountId: String, result: SyncResult, loginVersion: Int) {
        when (result) {
            is SyncResult.NeedsLogin -> pauses.pauseForLogin(accountId, loginVersion)
            is SyncResult.RetryLater ->
                pauses.hold(accountId, result.notBeforeMillis, clock(), loginVersion)
            is SyncResult.Ok, SyncResult.Failed -> Unit
        }
    }

    private fun toleranceFor(trigger: String) =
        if (trigger == SyncTrigger.WATCHDOG) WATCHDOG_TOLERANCE_MILLIS else DUE_TOLERANCE_MILLIS

    private fun SyncResult.word() = when (this) {
        is SyncResult.Ok -> SyncWord.OK
        is SyncResult.RetryLater -> SyncWord.RETRY_LATER
        SyncResult.NeedsLogin -> SyncWord.NEEDS_LOGIN
        SyncResult.Failed -> SyncWord.FAILED
    }
}
