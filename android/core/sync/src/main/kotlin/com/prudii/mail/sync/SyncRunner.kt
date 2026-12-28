package com.prudii.mail.sync

import android.content.Context
import android.util.Log
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.net.TroubleSink
import com.prudii.mail.mail.net.cleanCause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val TAG = "PrudiiSync"

/** Upper limit for one run, whatever started it. */
internal const val RUN_LIMIT_MILLIS = 90_000L

/** Periodic jobs drift; an account skipped as barely too early would wait a whole period. */
private const val WATCHDOG_TOLERANCE_MILLIS = 5 * 60_000L

/** Cancels a run that used up its time. */
internal class RunTimeLimit : CancellationException("time limit")

/** Whether the work took too long, as opposed to not being wanted any more. */
fun CancellationException.isTimeLimit() = this is TimeoutCancellationException || this is RunTimeLimit

/** The only way to fetch accounts. Never runs twice at once in this process. */
class SyncRunner internal constructor(
    private val context: Context,
    private val accounts: AccountStore,
    private val syncer: MailSyncer,
    private val scheduler: SyncScheduler,
    private val pauses: SyncPauseStore,
    private val log: SyncLog,
    private val clock: () -> Long,
    private val settings: SyncSettings,
) {
    private val lock = Mutex()

    /**
     * Fetches all due accounts in parallel. Waits for a run in progress and then looks again
     * for what is due. [trigger] is one of [SyncTrigger].
     */
    suspend fun runDue(trigger: String): Map<String, SyncResult> =
        run(trigger) { SyncRequest(due = true) }

    /** Like [runDue], but completes [turn] when the run in progress is over and this one starts. */
    internal suspend fun runDue(trigger: String, turn: CompletableJob): Map<String, SyncResult> =
        run(trigger) { SyncRequest(due = true).also { turn.complete() } }

    /**
     * Fetches these accounts whether they are due or not, also those with
     * [com.prudii.mail.data.SyncMode.MANUAL]. Waits for a run in progress. The result has no
     * entry for accounts that are unknown, wait for a new login, are on hold or wait for Wi-Fi.
     */
    suspend fun runAccounts(ids: Set<String>, trigger: String): Map<String, SyncResult> =
        run(trigger) { SyncRequest(ids) }

    /**
     * Like [runAccounts] for one account, but the time counts from its turn on. For work in several parts: the
     * accounts that wait take their turn in between. Null if the time was up.
     */
    suspend fun runPart(id: String, trigger: String, limitMillis: Long): Map<String, SyncResult>? = lock.withLock {
        withTimeoutOrNull(limitMillis) { runNow(trigger, {}) { SyncRequest(setOf(id)) } }
    }

    /**
     * Asks for the [request] when it is its turn, so that a caller giving up earlier keeps it.
     * Without a call of [started] nothing was fetched, and the request can be made again.
     */
    internal suspend fun run(
        trigger: String,
        started: () -> Unit = {},
        request: () -> SyncRequest,
    ): Map<String, SyncResult> = lock.withLock { runNow(trigger, started, request) }

    /** Only with the [lock]. */
    private suspend fun runNow(
        trigger: String,
        started: () -> Unit,
        request: () -> SyncRequest,
    ): Map<String, SyncResult> {
        val asked = request()
        val selected = scheduler.rescheduleBeforeSync(toleranceFor(trigger), asked)
        currentCoroutineContext().ensureActive()
        started()
        if (selected.isEmpty()) {
            logRequest(asked, SyncWord.NONE_DUE, trigger)
            return emptyMap()
        }
        val startedAt = clock()
        val results = coroutineScope {
            selected.map { account -> async { attempt(account, trigger)?.let { account.id to it } } }.awaitAll().filterNotNull().toMap()
        }
        scheduler.rescheduleAfterSync(selected.associate { it.id to startedAt })
        return results
    }

    /**
     * Logs [word] for each account of the [request], or for all accounts if it asks for the due
     * ones. For runs that fetch nothing. Never throws, except for a cancellation.
     */
    internal suspend fun logRequest(request: SyncRequest, word: String, trigger: String = SyncTrigger.EVENT) {
        try {
            val now = clock()
            val conditions = context.deviceConditions()
            for (account in accounts.schedules()) {
                if (!request.due && account.id !in request.ids) continue
                log.add(
                    SyncLogEntry(
                        account.kind, null, now, now, trigger,
                        conditions.doze, conditions.bucket, conditions.network, word,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Request not logged: ${e.javaClass.simpleName}")
        }
    }

    /**
     * True if the account is Wi-Fi only, the device is on mobile data and [trigger] is not a manual one: it is then
     * left for Wi-Fi (and logged) and must not be fetched. Fetching by hand ignores the setting.
     */
    suspend fun holdsForWifi(id: String, trigger: String): Boolean {
        if (trigger == SyncTrigger.MANUAL) return false
        if (accounts.schedules().firstOrNull { it.id == id }?.wifiOnly != true) return false
        if (context.deviceConditions().network != "mobile") return false
        pauses.waitForWifi(id)
        logRequest(SyncRequest(setOf(id)), SyncWord.NO_WIFI, trigger)
        return true
    }

    /** Arms the alarm at once, even while another run holds the lock. */
    internal suspend fun repairAlarm(trigger: String) {
        scheduler.rescheduleBeforeSync(toleranceFor(trigger))
    }

    /** Null if the account was skipped because it waits for Wi-Fi. */
    private suspend fun attempt(account: DueAccount, trigger: String): SyncResult? {
        val startedAt = clock()
        val conditions = context.deviceConditions()
        // The syncer names the step that failed in it; an exception that gets out of the syncer is named here.
        val trouble = TroubleSink()
        var thrown: String? = null
        fun logResult(result: String, newMails: Int? = null) = log.add(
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
                newMails = newMails,
                cause = if (result == SyncWord.OK) null else thrown ?: trouble.cause,
            ),
        )

        if (account.wifiOnly && trigger != SyncTrigger.MANUAL && conditions.network == "mobile") {
            // Counts as a run: the next one follows at the normal interval, not in a loop. Opening the app does not:
            // it must not push back the next due run.
            if (trigger != SyncTrigger.OPEN) accounts.markRun(account.id, startedAt)
            pauses.waitForWifi(account.id)
            logResult(SyncWord.NO_WIFI)
            return null
        }
        pauses.gotWifi(account.id)
        val loginVersion = pauses.loginVersion(account.id)
        val result = try {
            accounts.markRun(account.id, startedAt)
            pauses.fetched(account.id)
            val scope = scopeFor(trigger, settings.coreFoldersOnly, settings.restHours, pauses.fullRunAt(account.id), startedAt)
            withContext(trouble) { syncer.sync(account.id, scope) }.also {
                remember(account.id, it, loginVersion)
                if (scope == FetchScope.ALL && it is SyncResult.Ok) pauses.markFullRun(account.id, startedAt)
            }
        } catch (e: CancellationException) {
            // While this run is active, the cancellation is the syncer's own failure and must
            // not cancel the others.
            if (!currentCoroutineContext().isActive) {
                logResult(if (e.isTimeLimit()) SyncWord.TIMEOUT else SyncWord.CANCELLED)
                throw e
            }
            SyncResult.Failed
        } catch (e: Exception) {
            // Only the type: messages may contain addresses or server replies.
            Log.w(TAG, "Sync failed: ${e.javaClass.simpleName}")
            thrown = cleanCause("error-" + e.javaClass.simpleName)
            SyncResult.Failed
        }
        logResult(result.word(), (result as? SyncResult.Ok)?.newMails)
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
