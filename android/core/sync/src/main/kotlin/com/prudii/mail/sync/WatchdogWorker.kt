package com.prudii.mail.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Repairs a missing alarm and fetches what is due. The only trigger without battery access. */
class WatchdogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val core = applicationContext.syncCore ?: return Result.success()
        try {
            withContext(core.dispatcher) {
                withTimeoutOrNull(RUN_LIMIT_MILLIS) {
                    core.runner.repairAlarm(SyncTrigger.WATCHDOG)
                    core.runner.runDue(SyncTrigger.WATCHDOG)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Watchdog failed: ${e.javaClass.simpleName}")
        }
        // Never retry: the next period comes anyway, and a backoff would only delay it.
        return Result.success()
    }
}
