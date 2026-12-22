package com.prudii.mail.sync

import android.app.AlarmManager
import android.app.PendingIntent
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlarmManager

class SyncSchedulerTest : SyncTestBase() {
    private val none = SyncPlan(
        idleAccounts = emptySet(),
        runService = false,
        nextAlarmAt = null,
        workerMinutes = null,
        slower = emptyMap(),
    )

    @Test
    fun applyTwiceLeavesOneAlarmAndOneJob() {
        val plan = none.copy(nextAlarmAt = now + 5 * MIN, workerMinutes = 15)
        core.scheduler.apply(plan)
        val job = watchdogs.single()
        core.scheduler.apply(plan)

        val alarm = alarms.single()
        assertEquals(now + 5 * MIN, alarm.triggerAtMs)
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.getType())
        assertTrue(alarm.isAllowWhileIdle)
        assertEquals(job.id, watchdogs.single().id)
        assertEquals(job.generation, watchdogs.single().generation)
    }

    @Test
    fun changedMinutesUpdateTheJob() {
        core.scheduler.apply(none.copy(workerMinutes = 15))
        core.scheduler.apply(none.copy(workerMinutes = 30))
        assertEquals(30 * MIN, watchdogs.single().periodicityInfo?.repeatIntervalMillis)
    }

    @Test
    fun emptyPlanCancelsEverything() {
        core.scheduler.apply(none.copy(nextAlarmAt = now + 5 * MIN, workerMinutes = 15))
        core.scheduler.apply(none)
        assertTrue(alarms.isEmpty())
        assertTrue(watchdogs.isEmpty())
    }

    @Test
    fun hangingWorkManagerDoesNotBlockThePlan() {
        val held = LinkedBlockingQueue<Runnable>()
        var hanging = true
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder()
                .setExecutor { it.run() }
                .setTaskExecutor { if (hanging) held.add(it) else it.run() }
                .build(),
        )
        val applied = thread(isDaemon = true) {
            core.scheduler.apply(none.copy(nextAlarmAt = now + 5 * MIN, workerMinutes = 15))
        }
        applied.join(15_000)
        val stuck = applied.isAlive
        // Otherwise closing the database would hang too.
        hanging = false
        while (true) (held.poll() ?: break).run()
        assertFalse(stuck)
        assertEquals(1, alarms.size)
        assertEquals(1, plans.size)
    }

    @Implements(AlarmManager::class)
    class NoExactAlarms : ShadowAlarmManager() {
        @Implementation
        override fun setExactAndAllowWhileIdle(type: Int, at: Long, operation: PendingIntent?) =
            throw SecurityException()
    }

    @Test
    @Config(shadows = [NoExactAlarms::class])
    fun fallsBackToAnInexactAlarm() {
        core.scheduler.apply(none.copy(nextAlarmAt = now + 5 * MIN))
        assertEquals(now + 5 * MIN, alarms.single().triggerAtMs)
        assertTrue(alarms.single().isAllowWhileIdle)
    }

    @Test
    fun batteryAccessAndKeepAliveAreReadEveryTime() = testScope.runTest {
        store.put("a", lastRunAt = now)
        core.scheduler.reschedule()
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
        assertFalse(plans.last().runService)

        core.settings.keepAlive = true
        core.scheduler.reschedule()
        assertTrue(plans.last().runService)

        exempt(false)
        core.scheduler.reschedule()
        assertTrue(alarms.isEmpty())
        assertFalse(plans.last().runService)
        assertEquals(1, watchdogs.size)
    }

    @Test
    fun loginPausedAccountCausesNoAlarm() = testScope.runTest {
        store.put("a")
        core.pauses.pauseForLogin("a", version = 0)
        core.scheduler.reschedule()
        assertTrue(alarms.isEmpty())
        assertTrue(watchdogs.isEmpty())
    }

    @Test
    fun accountOnHoldCausesNoOneSecondAlarm() = testScope.runTest {
        store.put("a", lastRunAt = now - 60 * MIN)
        core.pauses.hold("a", now + 10 * MIN, now, version = 0)
        core.scheduler.reschedule()
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
    }
}
