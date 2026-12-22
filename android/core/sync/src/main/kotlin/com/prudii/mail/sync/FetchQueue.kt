package com.prudii.mail.sync

import android.util.Log
import com.prudii.mail.data.SyncResult
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Runs in a row that did not even start to fetch before the requests are given up. */
private const val MAX_IDLE_ROUNDS = 2

/** Time to the second try of a failed fetch, for a server that is only briefly disturbed. */
private const val REPEAT_DELAY_MILLIS = 30_000L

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

    /** From here on the run has its full time, so the device must stay awake that long too. */
    private fun take(): SyncRequest = synchronized(lock) {
        stayAwake(true)
        waiting.also { waiting = SyncRequest() }
    }

    private suspend fun work() {
        var idleRounds = 0
        // Accounts whose failed fetch was already repeated once.
        val repeated = mutableSetOf<String>()
        while (true) {
            val turn = Job()
            // Set while a request is taken, but its accounts are not being fetched yet.
            val taken = AtomicReference<SyncRequest?>()
            val started = AtomicBoolean()
            val results = AtomicReference<Map<String, SyncResult>?>()
            scope.runLimited(turn) {
                // Taken only when it is our turn; a run elsewhere may use up all the time.
                results.set(
                    runner.run(
                        SyncTrigger.SERVICE,
                        started = {
                            started.set(true)
                            taken.set(null)
                        },
                    ) {
                        take().also {
                            taken.set(it)
                            turn.complete()
                        }
                    },
                )
            }
            idleRounds = if (started.get()) 0 else idleRounds + 1
            // The connection does not report the same mail again, so a failure is repeated once.
            val failed = results.get().orEmpty().filterValues { it == SyncResult.Failed }.keys
            repeated.removeAll(results.get().orEmpty().filterValues { it != SyncResult.Failed }.keys)
            val again = failed - repeated
            repeated += again
            var givenUp: SyncRequest? = null
            synchronized(lock) {
                // For example after a failure of the store.
                taken.getAndSet(null)?.let { waiting += it }
                if (idleRounds >= MAX_IDLE_ROUNDS) {
                    // Another run hangs or the store fails. The watchdog fetches these accounts later.
                    Log.w(TAG, "Fetch given up")
                    givenUp = waiting
                    waiting = SyncRequest()
                }
                if (again.isNotEmpty()) waiting += SyncRequest(again)
            }
            // Outside the lock, with the queue still busy: it reads the account list.
            givenUp?.let { runner.logRequest(it, SyncWord.FETCH_GIVEN_UP) }
            if (again.isNotEmpty()) delay(REPEAT_DELAY_MILLIS)
            val empty = synchronized(lock) {
                active = !waiting.isEmpty
                stayAwake(active)
                !active
            }
            if (empty) return onEmpty()
        }
    }
}
