package com.prudii.mail.sync

import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FetchQueueTest : SyncTestBase() {
    private val awake = mutableListOf<Boolean>()
    private var empties = 0

    private fun newQueue() = FetchQueue(
        CoroutineScope(StandardTestDispatcher(testScope.testScheduler)),
        core.runner,
        { awake += it },
    ) { empties++ }

    @Test
    fun aRequestDuringTheGiveUpLogIsNotAnotherWorker() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = { if (it == "b") delay(200_000); SyncResult.Ok(0) }
        val queue = newQueue()
        launch { core.runner.runAccounts(setOf("b"), SyncTrigger.ALARM) }
        runCurrent()
        queue.fetch("a")
        var armed = true
        store.beforeRead = {
            if (armed) {
                armed = false
                queue.fetch("a")
            }
        }
        advanceUntilIdle()
        assertEquals(1, empties)
        assertEquals(1, awake.count { !it })
    }
}
