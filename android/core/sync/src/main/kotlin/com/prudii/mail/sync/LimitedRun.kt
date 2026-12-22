package com.prudii.mail.sync

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Time for a cancelled run to write its log entries while the device is still awake. */
private const val CANCEL_GRACE_MILLIS = 2_000L

/** Returns when [work] ended, failed or used up [RUN_LIMIT_MILLIS], even if it is blocked then. */
internal suspend fun CoroutineScope.runLimited(work: suspend () -> Unit) {
    val run = launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sync run failed: ${e.javaClass.simpleName}")
        }
    }
    // Not a timeout around the run itself: that would wait for a blocked syncer.
    if (withTimeoutOrNull(RUN_LIMIT_MILLIS) { run.join() } == null) {
        run.cancel(RunTimeLimit())
        withTimeoutOrNull(CANCEL_GRACE_MILLIS) { run.join() }
    }
}
