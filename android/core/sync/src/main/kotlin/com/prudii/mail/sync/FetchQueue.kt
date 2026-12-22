package com.prudii.mail.sync

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Runs in which the requests did not even get their turn before they are given up. */
private const val MAX_IDLE_ROUNDS = 2

/** Collects fetch requests of the running service, so that a burst of new mails costs one run. */
internal class FetchQueue(
    private val scope: CoroutineScope,
    private val runner: SyncRunner,
    private val stayAwake: (Boolean) -> Unit,
    private val onEmpty: () -> Unit,
) {
    private val lock = Any()

    // Both guarded by lock.
    private var waiting = SyncRequest()
    private var active = false

    val isBusy get() = synchronized(lock) { active }

    /** Fetches the account even if it is not due. */
    fun fetch(accountId: String) = add(SyncRequest(setOf(accountId)))

    fun fetchDue() = add(SyncRequest(due = true))

    private fun add(request: SyncRequest) {
        synchronized(lock) {
            waiting += request
            if (active) return
            active = true
            stayAwake(true)
        }
        scope.launch { work() }
    }

    private fun take(): SyncRequest = synchronized(lock) { waiting.also { waiting = SyncRequest() } }

    private suspend fun work() {
        var idleRounds = 0
        while (true) {
            var taken = false
            scope.runLimited {
                // Taken only when it is our turn; a run elsewhere may use up all the time.
                runner.run(SyncTrigger.SERVICE) { taken = true; take() }
            }
            idleRounds = if (taken) 0 else idleRounds + 1
            synchronized(lock) {
                if (idleRounds >= MAX_IDLE_ROUNDS) {
                    // Another run hangs. The watchdog fetches these accounts later.
                    Log.w(TAG, "Fetch given up")
                    waiting = SyncRequest()
                }
                active = !waiting.isEmpty
                stayAwake(active)
            }
            if (!isBusy) return onEmpty()
        }
    }
}
