package com.prudii.mail.sync

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Android allows a receiver about 10 seconds. */
private const val RESCHEDULE_LIMIT_MILLIS = 8_000L

/**
 * Arms a provisional alarm at once, then runs [reschedule] and [afterwards], the latter even
 * if [reschedule] failed or took too long.
 * The broadcast stays open until both are done.
 */
internal fun BroadcastReceiver.rescheduleAsync(
    core: SyncCore,
    reschedule: suspend () -> Unit,
    afterwards: suspend () -> Unit = {},
) {
    core.scheduler.armProvisionalAlarm()
    val broadcast: BroadcastReceiver.PendingResult? = goAsync()
    core.scope.launch {
        try {
            try {
                withTimeoutOrNull(RESCHEDULE_LIMIT_MILLIS) { reschedule() }
                    ?: Log.w(TAG, "Not rescheduled: time limit")
            } catch (e: Exception) {
                // A stray cancellation from the store is a failure like any other.
                ensureActive()
                Log.w(TAG, "Not rescheduled: ${e.javaClass.simpleName}")
            }
            afterwards()
        } finally {
            broadcast?.finish()
        }
    }
}
