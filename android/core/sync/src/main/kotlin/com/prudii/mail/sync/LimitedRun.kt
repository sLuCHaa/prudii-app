package com.prudii.mail.sync

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Time for a cancelled run to write its log entries while the device is still awake. */
private const val CANCEL_GRACE_MILLIS = 2_000L

/**
 * Returns when [work] ended, failed or used up [RUN_LIMIT_MILLIS], even if it is blocked then.
 * If [work] has to wait for its turn, it completes [turn] when that comes: the waiting has the
 * same limit, but does not shorten the time for the work itself.
 */
internal suspend fun CoroutineScope.runLimited(
    turn: CompletableJob? = null,
    work: suspend () -> Unit,
) {
    val run = launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sync run failed: ${e.javaClass.simpleName}")
        }
    }
    if (turn != null) run.invokeOnCompletion { turn.complete() }
    // Not a timeout around the run itself: that would wait for a blocked syncer.
    val inTime = (turn == null || turn.endsInTime()) && run.endsInTime()
    if (!inTime) {
        run.cancel(RunTimeLimit())
        withTimeoutOrNull(CANCEL_GRACE_MILLIS) { run.join() }
    }
}

private suspend fun Job.endsInTime() = withTimeoutOrNull(RUN_LIMIT_MILLIS) { join() } != null
