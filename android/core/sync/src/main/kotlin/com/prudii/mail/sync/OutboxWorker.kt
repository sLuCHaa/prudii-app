package com.prudii.mail.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

const val OUTBOX_NOW = "outbox-now"
const val OUTBOX_LATER = "outbox-later"

/** After a failure of the run itself: look again soon. */
private const val RETRY_MILLIS = 60_000L

/** Implemented by the Application, like [SyncCoreProvider]. Null: not ready, the worker ends without doing anything. */
interface OutboxProvider {
    val outbox: OutboxRunner?
    val outboxClock: () -> Long get() = System::currentTimeMillis
}

/**
 * Two unique works, so that one never cancels the other:
 * - "outbox-now" sends. It is queued behind a running send ([ExistingWorkPolicy.APPEND_OR_REPLACE]), never replaces it.
 * - "outbox-later" is a timer. It sends nothing and only calls [now] when it fires.
 *
 * "Nur im WLAN" does not apply: a mail the user sent goes out on mobile data too.
 */
class OutboxScheduler(context: Context) {
    private val work = WorkManager.getInstance(context.applicationContext)

    fun now(delayMillis: Long = 0) {
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(OUTBOX_NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun later(delayMillis: Long) {
        val request = OneTimeWorkRequestBuilder<OutboxLaterWorker>()
            .setInitialDelay(delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(OUTBOX_LATER, ExistingWorkPolicy.REPLACE, request)
    }
}

/** Runs the outbox once and sets the timer for the next due mail. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val provider = applicationContext as? OutboxProvider ?: return Result.success()
        val runner = provider.outbox ?: return Result.success()
        val scheduler = OutboxScheduler(applicationContext)
        try {
            val next = runner.run()
            if (next != null) scheduler.later(next - provider.outboxClock())
        } catch (e: CancellationException) {
            // The system stopped us. The timer, not now(): now() would queue behind this very work.
            scheduler.later(RETRY_MILLIS)
            throw e
        } catch (e: Exception) {
            Log.w("OutboxWorker", "Outbox run failed: ${e.javaClass.simpleName}")
            scheduler.later(RETRY_MILLIS)
        }
        return Result.success()
    }
}

/** The timer: wakes the sender and nothing else, so that it cannot cancel a send. */
class OutboxLaterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        OutboxScheduler(applicationContext).now()
        return Result.success()
    }
}
