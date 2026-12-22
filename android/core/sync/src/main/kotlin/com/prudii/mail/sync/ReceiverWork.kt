package com.prudii.mail.sync

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Android allows a receiver about 10 seconds. */
private const val RESCHEDULE_LIMIT_MILLIS = 8_000L

/**
 * Runs [reschedule] and then [afterwards], even if [reschedule] failed or took too long.
 * The broadcast stays open until both are done.
 */
internal fun BroadcastReceiver.rescheduleAsync(
    core: SyncCore,
    reschedule: suspend () -> Unit,
    afterwards: suspend () -> Unit = {},
) {
    val broadcast: BroadcastReceiver.PendingResult? = goAsync()
    core.scope.launch {
        try {
            try {
                withTimeoutOrNull(RESCHEDULE_LIMIT_MILLIS) { reschedule() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Not rescheduled: ${e.javaClass.simpleName}")
            }
            afterwards()
        } finally {
            broadcast?.finish()
        }
    }
}
