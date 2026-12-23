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

    @Test
    fun aFailedFetchIsTriedOnceMore() = testScope.runTest {
        store.put("a")
        var first = true
        syncer.onSync = { if (first) SyncResult.Failed.also { first = false } else SyncResult.Ok(0) }
        val queue = newQueue()
        queue.fetch("a")
        runCurrent()
        assertEquals(listOf("a"), syncer.calls)
        advanceUntilIdle()
        assertEquals(listOf("a", "a"), syncer.calls)
        assertEquals(1, empties)
    }

    @Test
    fun missedSignalGetsAlarm() = testScope.runTest {
        store.put("a", lastRunAt = now)
        val end = now + 3 * MIN
        core.pauses.hold("a", end, now, version = 0)
        val queue = newQueue()
        queue.fetch("a")
        runCurrent()
        assertEquals(emptyList<String>(), syncer.calls)
        assertEquals("one alarm, at the end of the break", listOf(end), alarmTimes)

        advanceTimeBy(3 * MIN)
        runCurrent()
        queue.fetchDue()
        runCurrent()
        assertEquals(listOf("a"), syncer.calls)
        queue.fetchDue()
        runCurrent()
        assertEquals("exactly one fetch", listOf("a"), syncer.calls)
    }

    @Test
    fun holdWithoutSignal() = testScope.runTest {
        store.put("a", lastRunAt = now)
        core.pauses.hold("a", now + 3 * MIN, now, version = 0)
        core.scheduler.reschedule()
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
    }

    @Test
    fun earlierAlarmWins() = testScope.runTest {
        store.put("a", lastRunAt = now)
        val start = now
        core.pauses.hold("a", start + 8 * MIN, start, version = 0)
        val queue = newQueue()
        queue.fetch("a")
        runCurrent()
        assertEquals(listOf(start + 5 * MIN), alarmTimes)

        advanceTimeBy(5 * MIN)
        runCurrent()
        queue.fetchDue()
        runCurrent()
        assertEquals("skipped in the break", emptyList<String>(), syncer.calls)
        assertEquals(listOf(start + 8 * MIN), alarmTimes)

        advanceTimeBy(3 * MIN)
        runCurrent()
        queue.fetchDue()
        runCurrent()
        assertEquals(listOf("a"), syncer.calls)
    }

    @Test
    fun aFailedFetchIsNotRepeatedForever() = testScope.runTest {
        store.put("a")
        syncer.onSync = { SyncResult.Failed }
        val queue = newQueue()
        queue.fetch("a")
        advanceUntilIdle()
        advanceTimeBy(10 * MIN)
        assertEquals(listOf("a", "a"), syncer.calls)
        assertEquals(1, empties)
    }
}
