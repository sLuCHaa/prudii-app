package com.prudii.mail.sync

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@OptIn(ExperimentalCoroutinesApi::class)
class AlarmChainTest : SyncTestBase() {
    private fun fireAlarm(context: Context = app) {
        SyncAlarmReceiver().onReceive(context, Intent())
        testScope.runCurrent()
    }

    private val startedService: Intent? get() = shadowOf(app as Application).nextStartedService

    private fun startService(intent: Intent? = Intent()): ServiceController<SyncBurstService> =
        Robolectric.buildService(SyncBurstService::class.java, intent).create().startCommand(0, 1)

    private fun wakeLockHeld() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

    @Test
    fun receiverArmsNextAlarmBeforeSync() = testScope.runTest {
        store.put("a", lastRunAt = now - 20 * MIN)
        syncer.onSync = { error("broken") }

        fireAlarm()

        // A full interval away, although the store still says overdue.
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
        assertTrue(syncer.calls.isEmpty())
        val start = startedService
        assertEquals(SyncBurstService::class.java.name, start?.component?.className)

        startService(start)
        runCurrent()
        assertEquals(listOf("a"), syncer.calls)
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
        assertEquals(listOf("failed"), loggedResults)
    }

    private fun assertAlarmSurvives(brokenRead: suspend () -> Unit) = testScope.runTest {
        store.put("a")
        store.beforeRead = brokenRead
        val firedAt = now

        fireAlarm()
        // Armed before the store answers.
        assertEquals(listOf(firedAt + 5 * MIN), alarmTimes)

        advanceTimeBy(8_001)
        assertEquals(listOf(firedAt + 5 * MIN), alarmTimes)
        assertEquals(SyncBurstService::class.java.name, startedService?.component?.className)
    }

    @Test
    fun alarmSurvivesAThrowingStore() = assertAlarmSurvives { throw IOException("broken") }

    @Test
    fun alarmSurvivesAHangingStore() = assertAlarmSurvives { awaitCancellation() }

    @Test
    fun alarmSurvivesATimeoutInsideTheStore() =
        assertAlarmSurvives { withTimeout(1_000) { awaitCancellation() } }

    @Test
    fun realPlanCancelsTheProvisionalAlarm() = testScope.runTest {
        store.put("a", mode = SyncMode.MANUAL)
        fireAlarm()
        assertTrue(alarms.isEmpty())
    }

    @Test
    fun refusedStartWithAHangingStoreReleasesTheWakeLock() = testScope.runTest {
        store.put("a")
        store.beforeRead = { awaitCancellation() }
        fireAlarm(RefusingApp(app))
        advanceTimeBy(8_001)
        assertFalse(wakeLockHeld())
        assertEquals(1, alarms.size)
    }

    private fun assertRescheduleSurvives(brokenRead: suspend () -> Unit) = testScope.runTest {
        store.put("a", lastRunAt = now)
        store.beforeRead = brokenRead
        val bootedAt = now
        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        advanceTimeBy(8_001)
        assertEquals(listOf(bootedAt + 5 * MIN), alarmTimes)
    }

    @Test
    fun rescheduleSurvivesAThrowingStore() = assertRescheduleSurvives { throw IOException("broken") }

    @Test
    fun rescheduleSurvivesAHangingStore() = assertRescheduleSurvives { awaitCancellation() }

    @Test
    fun deviceStaysAwakeUntilTheServiceIsDone() = testScope.runTest {
        store.put("a")
        syncer.onSync = { delay(1_000); SyncResult.Ok(0) }
        fireAlarm()
        val handover = ShadowPowerManager.getLatestWakeLock()
        assertTrue(handover.isHeld)

        val service = startService(startedService).get()
        val work = ShadowPowerManager.getLatestWakeLock()
        assertFalse(handover.isHeld)
        assertTrue(work !== handover && work.isHeld)
        assertFalse(shadowOf(service).isStoppedBySelf)

        advanceTimeBy(1_001)
        assertFalse(work.isHeld)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    private class RefusingApp(private val app: TestApp) : ContextWrapper(app), SyncCoreProvider {
        override val syncCore get() = app.syncCore
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent?) =
            throw IllegalStateException("not allowed")
    }

    @Test
    fun refusedServiceStartIsLogged() = testScope.runTest {
        store.put("a")
        fireAlarm(RefusingApp(app))
        assertEquals(listOf("refused"), loggedResults)
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun heldFetchKeepsAShortServiceUntilItEnds() = testScope.runTest {
        store.put("a") // due, but a hold fetches nothing itself
        var done = false
        launch { core.keepAlive { delay(60_000); done = true } }
        runCurrent()
        val start = startedService
        assertEquals(ACTION_HOLD, start?.action)
        assertEquals(SyncBurstService::class.java.name, start?.component?.className)

        val service = startService(start).get()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE, service.foregroundServiceType)
        runCurrent()
        assertTrue(syncer.calls.isEmpty())
        assertFalse(shadowOf(service).isStoppedBySelf)

        advanceTimeBy(60_001)
        assertTrue(done)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun heldFetchThatEndedBeforeTheServiceStartedStopsItAtOnce() = testScope.runTest {
        core.keepAlive { }
        val service = startService(startedService).get()
        runCurrent()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun refusedHoldLeavesTheFetchAsItWas() = testScope.runTest {
        var ran = false
        val refusing = newCore(context = RefusingApp(app))
        assertEquals("result", refusing.keepAlive { ran = true; "result" })
        assertTrue(ran)
        assertEquals(0, refusing.holdCount.value)
        assertTrue(loggedResults.isEmpty())
    }

    @Test
    fun heldFetchThatFailsStillLetsTheServiceGo() = testScope.runTest {
        try {
            core.keepAlive { error("broken") }
        } catch (_: IllegalStateException) {
        }
        assertEquals(0, core.holdCount.value)
    }

    @Test
    fun twoHeldFetchesKeepTheServiceUntilTheLastIsDone() = testScope.runTest {
        launch { core.keepAlive { delay(10_000) } }
        launch { core.keepAlive { delay(30_000) } }
        runCurrent()
        val service = startService(startedService).get()
        advanceTimeBy(10_001)
        assertFalse(shadowOf(service).isStoppedBySelf)
        advanceTimeBy(20_000)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    private fun assertRescheduledOn(action: String) = testScope.runTest {
        store.put("a", lastRunAt = now)
        app.sendBroadcast(Intent(action).setPackage(app.packageName))
        shadowOf(app.mainLooper).idle()
        runCurrent()
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
    }

    @Test
    fun rescheduleOnBoot() = assertRescheduledOn(Intent.ACTION_BOOT_COMPLETED)

    @Test
    fun rescheduleOnPackageReplaced() = assertRescheduledOn(Intent.ACTION_MY_PACKAGE_REPLACED)

    @Test
    fun rescheduleOnTimeSet() = assertRescheduledOn(Intent.ACTION_TIME_CHANGED)

    @Test
    fun rescheduleOnTimezoneChanged() = assertRescheduledOn(Intent.ACTION_TIMEZONE_CHANGED)

    @Test
    fun foreignActionIsIgnored() = testScope.runTest {
        store.put("a", lastRunAt = now)
        RescheduleReceiver().onReceive(app, Intent("com.example.OTHER"))
        runCurrent()
        assertTrue(alarms.isEmpty())
    }

    @Test
    fun serviceIsAShortForegroundService() = testScope.runTest {
        val service = startService().get()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE, service.foregroundServiceType)
        val channel = app.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(shadowOf(service).lastForegroundNotification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    @Config(sdk = [29])
    fun serviceRunsOnTheOldestAndroid() = testScope.runTest {
        store.put("a")
        val service = startService().get()
        assertNotNull(shadowOf(service).lastForegroundNotification)
        runCurrent()
        assertEquals(listOf("a"), syncer.calls)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun burstStopsAfter90Seconds() = testScope.runTest {
        store.put("a")
        syncer.onSync = { awaitCancellation() }
        val service = startService().get()

        advanceTimeBy(90_000)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(wakeLockHeld())

        runCurrent()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(wakeLockHeld())
        assertEquals(listOf("timeout"), loggedResults)
    }

    @Test
    fun systemTimeoutStopsTheService() = testScope.runTest {
        store.put("a")
        syncer.onSync = { awaitCancellation() }
        val service = startService().get()
        runCurrent()

        service.onTimeout(1)
        assertTrue(shadowOf(service).isStoppedBySelf)
        runCurrent()
        assertEquals(listOf("timeout"), loggedResults)
    }

    @Test
    fun secondStartWhileRunningKeepsTheServiceUntilBothAreDone() = testScope.runTest {
        store.put("a")
        store.put("b", lastRunAt = now - 4 * MIN)
        syncer.onSync = { delay(60_000); SyncResult.Ok(0) }
        val controller = startService()
        advanceTimeBy(45_000)
        controller.startCommand(0, 2)

        advanceTimeBy(15_001)
        assertEquals(listOf("a", "b"), syncer.calls)
        assertFalse(shadowOf(controller.get()).isStoppedBySelf)
        assertTrue(wakeLockHeld())

        advanceTimeBy(60_000)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertEquals(2, shadowOf(controller.get()).stopSelfId)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun watchdogRepairsMissingAlarm() = testScope.runTest {
        store.put("a", lastRunAt = now - MIN)
        assertTrue(alarms.isEmpty())
        runWatchdog()
        assertEquals(listOf(now + 4 * MIN), alarmTimes)
        assertTrue(syncer.calls.isEmpty())
    }

    @Test
    fun watchdogFetchesWithoutBatteryAccess() = testScope.runTest {
        exempt(false)
        store.put("a")
        runWatchdog()
        assertEquals(listOf("a"), syncer.calls)
        assertTrue(alarms.isEmpty())
    }

    @Test
    fun watchdogWaitingForARunKeepsItsFullTime() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = { delay(if (it == "b") 80_000 else 60_000); SyncResult.Ok(0) }
        launch { core.runner.runAccounts(setOf("b"), SyncTrigger.ALARM) }
        runCurrent()
        launch { runWatchdog() }
        advanceUntilIdle()
        assertEquals(listOf("ok", "ok"), loggedResults)
    }

    private suspend fun runWatchdog() {
        val worker = TestListenableWorkerBuilder<WatchdogWorker>(app).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
    }
}
