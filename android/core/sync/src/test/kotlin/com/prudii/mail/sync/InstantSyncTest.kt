package com.prudii.mail.sync

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.imap.IdleEvent
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowSystemClock

// ShadowAlarmManager has no other way to read these fields.
@Suppress("DEPRECATION")
@OptIn(ExperimentalCoroutinesApi::class)
class InstantSyncTest : SyncTestBase() {
    private val client = FakeImapClient()

    @Before
    fun useInstantSync() {
        app.syncCore = coreFor(app)
    }

    private fun coreFor(context: Context) =
        newCore(InstantSync(context, client, ::fakeConfig), context)

    private val startedService: Intent? get() = shadowOf(app as Application).nextStartedService

    private fun startService(intent: Intent? = Intent()): ServiceController<InstantSyncService> =
        Robolectric.buildService(InstantSyncService::class.java, intent).create().startCommand(0, 1)
            .also { testScope.runCurrent() }

    private fun send(index: Int, event: IdleEvent) {
        client.connections[index].send(event)
        testScope.runCurrent()
    }

    /** The test clock does not move Android's elapsed time, so waits are checked elsewhere. */
    private val instantAlarms get() = alarms.filter { it.type == AlarmManager.ELAPSED_REALTIME_WAKEUP }
    private val syncAlarms get() = alarms.filter { it.type == AlarmManager.RTC_WAKEUP }

    private fun wakeLockHeld() =
        checkNotNull(core.instantSync?.service).wakeLocks.any { it.isHeld }

    @Test
    fun planStartsTheServiceOnce() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        core.scheduler.reschedule()
        assertEquals(InstantSyncService::class.java.name, startedService?.component?.className)

        startService()
        core.scheduler.reschedule()
        runCurrent()
        assertNull(startedService)
        assertEquals(listOf("a"), client.accounts)
    }

    @Test
    fun noServiceWithoutNeed() = testScope.runTest {
        store.put("a", SyncMode.EVERY_5)
        core.scheduler.reschedule()
        assertNull(startedService)
    }

    @Test
    fun refusedStartIsNoCrash() = testScope.runTest {
        val refusing = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent?) =
                throw IllegalStateException("not allowed")
        }
        app.syncCore = coreFor(refusing)
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        core.scheduler.reschedule()
        assertEquals(1, watchdogs.size)
    }

    @Test
    fun restartWithoutIntentFindsItsPlan() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        val controller = Robolectric.buildService(InstantSyncService::class.java).create()
        val sticky = controller.get().onStartCommand(null, 0, 1)
        runCurrent()
        assertEquals(Service.START_STICKY, sticky)
        assertEquals(listOf("a"), client.accounts)
        assertFalse(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test
    fun restartWithoutNeedStops() = testScope.runTest {
        store.put("a", SyncMode.MANUAL)
        assertTrue(shadowOf(startService(null).get()).isStoppedBySelf)
        assertTrue(client.connections.isEmpty())
    }

    @Test
    fun stopsWhenThePlanNoLongerWantsIt() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        val controller = startService()
        send(0, IdleEvent.Ready)
        assertEquals(1, instantAlarms.size)

        store.put("a", SyncMode.EVERY_60, lastRunAt = now)
        core.scheduler.reschedule()
        runCurrent()
        assertTrue(client.open.isEmpty())
        assertTrue(instantAlarms.isEmpty())
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        controller.destroy()

        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        core.scheduler.reschedule()
        assertNotNull(startedService)
    }

    /** Runs only, without the events of the connections. */
    private fun runEntries() = core.log.entries().filter { it.trigger != SyncTrigger.EVENT }

    /** Results of runs, without the connection events. */
    private val runResults get() = runEntries().map { it.result }

    @Test
    fun runningFetchFinishesBeforeTheServiceStops() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        syncer.onSync = { delay(1_000); SyncResult.Ok(1) }
        val service = startService().get()
        send(0, IdleEvent.Ready)
        store.put("a", SyncMode.EVERY_60, lastRunAt = now)
        core.scheduler.reschedule()
        runCurrent()
        assertFalse(shadowOf(service).isStoppedBySelf)
        advanceTimeBy(1_001)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(listOf("ok"), runResults)
    }

    @Test
    fun noIdleCapabilityFallsBackToPolling() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        val service = startService().get()
        send(0, IdleEvent.NotSupported)
        assertEquals(IdleSupport.NO, store.schedules().single().idle)
        assertEquals(listOf(now + 5 * MIN), syncAlarms.map { it.triggerAtMs })
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun aRingAsksGraphOnce() = testScope.runTest {
        store.put("o", SyncMode.INSTANT, lastRunAt = now, kind = AccountKind.OUTLOOK)
        startService()
        send(0, IdleEvent.Ready)
        runCurrent()
        val before = syncer.calls.size
        send(0, IdleEvent.Changed)
        runCurrent()
        assertEquals(before + 1, syncer.calls.size)
        assertEquals("o", syncer.calls.last())
        assertEquals(0, client.inboxStateCalls)
    }

    @Test
    fun givingUpIsLogged() = testScope.runTest {
        store.put("o", SyncMode.INSTANT, lastRunAt = now, kind = AccountKind.OUTLOOK)
        store.put("i", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.NotSupported)
        runCurrent()
        assertEquals(listOf(SyncWord.BELL_OFF), loggedResults.filter { it == SyncWord.BELL_OFF })

        send(1, IdleEvent.NotSupported)
        runCurrent()
        assertEquals(1, loggedResults.count { it == SyncWord.BELL_OFF })
    }

    @Test
    fun rejectedLoginPausesTheAccount() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.NeedsLogin)
        assertTrue(core.pauses.needsLogin("a"))
        assertFalse(core.pauses.needsLogin("b"))
        assertEquals(listOf("a", "b"), client.accounts)
        assertEquals(listOf("b"), client.open)

        core.pauses.loginChanged("a")
        core.scheduler.reschedule()
        runCurrent()
        assertEquals(listOf("a", "b", "a"), client.accounts)
    }

    @Test
    fun newLoginReplacesTheConnectionAlthoughThePlanIsEqual() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.Ready)
        send(1, IdleEvent.Ready)

        core.pauses.loginChanged("a")
        core.scheduler.reschedule()
        runCurrent()
        assertEquals(listOf("a", "b", "a"), client.accounts)
        assertEquals(listOf("b", "a"), client.open)
    }

    @Test
    fun lateRejectionOfTheOldLoginDoesNotStopTheNewOne() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        core.pauses.loginChanged("a")
        send(0, IdleEvent.NeedsLogin)
        core.scheduler.reschedule()
        runCurrent()
        assertFalse(core.pauses.needsLogin("a"))
        assertEquals(listOf("a", "a"), client.accounts)
        assertEquals(listOf("a"), client.open)
    }

    @Test
    fun lateMissingIdleOfTheOldServerDoesNotCountForTheNewOne() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        core.pauses.loginChanged("a")
        send(0, IdleEvent.NotSupported)
        assertEquals(IdleSupport.UNKNOWN, store.schedules().single().idle)
        assertEquals(listOf("a", "a"), client.accounts)
    }

    @Test
    fun newLoginCountsEvenIfThePausedPlanWasNeverSeen() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        core.pauses.pauseForLogin("a", version = 0)
        core.scheduler.reschedule()
        core.pauses.loginChanged("a")
        core.scheduler.reschedule()
        runCurrent()
        assertEquals(listOf("a", "a"), client.accounts)
        assertEquals(listOf("a"), client.open)
    }

    @Test
    fun equalPlanWithoutANewLoginChangesNothing() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.Ready)
        core.scheduler.reschedule()
        runCurrent()
        assertEquals(listOf("a"), client.accounts)
    }

    @Test
    fun changeIsFetchedAlthoughNotDue() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.Ready)
        send(0, IdleEvent.Changed)
        assertEquals(listOf("a", "a"), syncer.calls)
        assertEquals(listOf("service", "service"), runEntries().map { it.trigger })
    }

    @Test
    fun changesDuringAFetchLeadToOneMore() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        var running = 0
        syncer.onSync = {
            assertEquals(1, ++running)
            delay(1_000)
            running--
            SyncResult.Ok(1)
        }
        startService()
        send(0, IdleEvent.Ready)
        repeat(3) { send(0, IdleEvent.Changed) }
        advanceTimeBy(5_000)
        assertEquals(listOf("a", "a"), syncer.calls)
    }

    @Test
    fun fetchWaitsForARunElsewhere() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.EVERY_5)
        syncer.onSync = { if (it == "b") delay(100_000); SyncResult.Ok(1) }
        startService()
        launch { core.runner.runDue(SyncTrigger.ALARM) }
        runCurrent()
        send(0, IdleEvent.Ready)
        // Longer than one run may take, but the request is not lost.
        advanceTimeBy(100_001)
        assertEquals(listOf("b", "a"), syncer.calls)
    }

    @Test
    fun fetchTakenLateHasItsFullTime() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.EVERY_5)
        syncer.onSync = { delay(if (it == "b") 60_000 else 80_000); SyncResult.Ok(1) }
        startService()
        launch { core.runner.runDue(SyncTrigger.ALARM) }
        runCurrent()
        send(0, IdleEvent.Ready)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_001)
        assertEquals(listOf("b", "a"), syncer.calls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(79))
        advanceTimeBy(79_000)
        assertTrue(wakeLockHeld())
        advanceTimeBy(1_001)
        assertEquals(listOf("ok", "ok"), runResults)
        assertFalse(wakeLockHeld())
    }

    private fun assertFetchedAfterOneBrokenRead(brokenRead: suspend () -> Unit) = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        var reads = 0
        store.beforeRead = { if (++reads == 1) brokenRead() }
        send(0, IdleEvent.Ready)
        advanceTimeBy(95_000)
        assertEquals(listOf("a"), syncer.calls)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun fetchSurvivesAStoreThatFailsOnce() =
        assertFetchedAfterOneBrokenRead { throw IOException("broken") }

    @Test
    fun fetchSurvivesAStoreThatHangsOnce() = assertFetchedAfterOneBrokenRead { awaitCancellation() }

    @Test
    fun fetchIsGivenUpIfTheStoreStaysBroken() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        store.beforeRead = { throw IOException("broken") }
        send(0, IdleEvent.Ready)
        assertTrue(syncer.calls.isEmpty())
        assertFalse(wakeLockHeld())
    }

    @Test
    fun hangingFetchEndsAfter90Seconds() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        syncer.onSync = { awaitCancellation() }
        startService()
        send(0, IdleEvent.Ready)
        assertTrue(wakeLockHeld())
        advanceTimeBy(90_001)
        assertEquals(listOf("timeout"), runResults)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun awakeOnlyWhileWorking() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        syncer.onSync = { delay(1_000); SyncResult.Ok(0) }
        startService()
        assertTrue(wakeLockHeld())
        send(0, IdleEvent.Ready)
        assertTrue(wakeLockHeld())
        advanceTimeBy(1_001)
        // Now only waiting in IDLE.
        assertFalse(wakeLockHeld())

        InstantAlarmReceiver().onReceive(app, Intent())
        assertTrue(wakeLockHeld())
        // Not due yet by Android's clock.
        runCurrent()
        assertFalse(wakeLockHeld())
    }

    @Test
    fun syncAlarmIsHandledByTheRunningService() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.EVERY_5, lastRunAt = now)
        startService()
        shadowOf(app as Application).clearStartedServices()
        advanceTimeBy(5 * MIN)
        SyncAlarmReceiver().onReceive(app, Intent())
        runCurrent()
        assertEquals(listOf("b"), syncer.calls)
        assertNull(startedService)
        assertEquals(listOf(now + 5 * MIN), syncAlarms.map { it.triggerAtMs })
        assertEquals("service", runEntries().single().trigger)
    }

    /** The receiver has found [service], but that one no longer or not yet works. */
    private fun assertBurstInsteadOf(service: InstantSyncService) {
        store.put("b", SyncMode.EVERY_5)
        shadowOf(app as Application).clearStartedServices()
        checkNotNull(core.instantSync).service = service
        SyncAlarmReceiver().onReceive(app, Intent())
        testScope.runCurrent()
        assertEquals(SyncBurstService::class.java.name, startedService?.component?.className)
        assertTrue(syncer.calls.isEmpty())
    }

    @Test
    fun burstTakesOverWhileTheServiceIsStarting() = testScope.runTest {
        assertBurstInsteadOf(Robolectric.buildService(InstantSyncService::class.java).create().get())
    }

    @Test
    fun burstTakesOverAfterTheServiceEnded() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        assertBurstInsteadOf(startService().destroy().get())
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test
    fun startWhileStoppingIsNotStopped() = testScope.runTest {
        store.put("a", SyncMode.EVERY_60, lastRunAt = now)
        val sync = checkNotNull(core.instantSync)
        lateinit var controller: ServiceController<InstantSyncService>
        var startedAgain = false
        val real = sync.latest
        // A new plan and its start arrive right after the last look at the old plan.
        val latest = object : MutableStateFlow<PlanUpdate?> by real {
            override var value: PlanUpdate?
                get() {
                    val seen = real.value
                    if (seen != null && sync.service == null && !startedAgain) {
                        startedAgain = true
                        real.value = PlanUpdate(seen.plan.copy(idleAccounts = setOf("a"), runService = true))
                        controller.startCommand(0, 2)
                    }
                    return seen
                }
                set(value) {
                    real.value = value
                }
        }
        InstantSync::class.java.getDeclaredField("latest").apply { isAccessible = true }.set(sync, latest)
        controller = Robolectric.buildService(InstantSyncService::class.java).create().startCommand(0, 1)
        runCurrent()
        assertTrue(startedAgain)
        assertEquals("a stop for the old start does nothing", 1, shadowOf(controller.get()).stopSelfId)
        assertTrue(sync.service === controller.get())
        assertEquals(listOf("a"), client.open)
    }

    @Test
    fun instantAlarmHasItsOwnPendingIntent() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        store.put("b", SyncMode.EVERY_5, lastRunAt = now)
        startService()
        assertEquals(1, instantAlarms.size)
        assertEquals(1, syncAlarms.size)
        assertTrue(instantAlarms.single().allowWhileIdle)
        val target = shadowOf(instantAlarms.single().operation).savedIntent.component
        assertEquals(InstantAlarmReceiver::class.java.name, target?.className)
    }

    @Test
    fun instantAlarmRenewsTheConnections() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.Ready)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(25))
        InstantAlarmReceiver().onReceive(app, Intent())
        runCurrent()
        assertEquals(1, client.connections.single().renewals)
        assertTrue(wakeLockHeld())
        send(0, IdleEvent.Ready)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun networkChangeReconnectsAtOnce() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        startService()
        send(0, IdleEvent.Ready)
        val callback = shadowOf(app.getSystemService(ConnectivityManager::class.java))
            .networkCallbacks.single()
        callback.onAvailable(ShadowNetwork.newInstance(1))
        runCurrent()
        assertEquals(1, client.connections.size)
        callback.onAvailable(ShadowNetwork.newInstance(2))
        callback.onBlockedStatusChanged(ShadowNetwork.newInstance(2), false)
        runCurrent()
        assertEquals(2, client.connections.size)
        assertEquals(listOf("a"), client.open)
    }

    @Test
    fun startWhileStoppingKeepsTheServiceWorking() = testScope.runTest {
        store.put("a", SyncMode.EVERY_60, lastRunAt = now)
        val controller = startService()
        assertNull(core.instantSync?.service)
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        core.scheduler.reschedule()
        assertNotNull(startedService)
        controller.startCommand(0, 2)
        runCurrent()
        assertEquals(listOf("a"), client.open)
        assertTrue(core.instantSync?.service === controller.get())
    }

    @Test
    fun instantAlarmRestartsAMissingService() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        InstantAlarmReceiver().onReceive(app, Intent())
        runCurrent()
        assertEquals(InstantSyncService::class.java.name, startedService?.component?.className)
    }

    @Test
    fun brokenStoreKeepsTheAlarmChain() = testScope.runTest {
        store.put("a", SyncMode.INSTANT)
        store.beforeRead = { throw IOException("broken") }
        val service = startService(null).get()
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(listOf(now + 5 * MIN), syncAlarms.map { it.triggerAtMs })
    }

    @Test
    fun endOfTheServiceClosesEverything() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        val controller = startService()
        val locks = controller.get().wakeLocks
        val connectivity = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        assertEquals(1, connectivity.networkCallbacks.size)
        controller.destroy()
        runCurrent()
        assertTrue(client.open.isEmpty())
        assertTrue(locks.none { it.isHeld })
        assertTrue(connectivity.networkCallbacks.isEmpty())
        assertNull(core.instantSync?.service)
    }

    @Test
    fun serviceTypeAndNotification() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        val service = startService().get()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, service.foregroundServiceType)
        val notification = shadowOf(service).lastForegroundNotification
        val channel = app.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertTrue(shadowOf(service).lastForegroundNotificationId != BURST_NOTIFICATION_ID)
    }

    @Test
    fun manifestExplainsTheSpecialUse() {
        val component = ComponentName(app, InstantSyncService::class.java)
        val info = app.packageManager.getServiceInfo(component, 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, info.foregroundServiceType)
        assertFalse(info.exported)
        // Robolectric does not know manifest properties.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val property = manifest.substringAfter(".InstantSyncService").substringBefore("</service>")
        assertTrue(PackageManager.PROPERTY_SPECIAL_USE_FGS_SUBTYPE in property)
        assertTrue(property.substringAfter("android:value=\"").substringBefore('"').isNotBlank())
    }

    @Test
    @Config(qualifiers = "de")
    fun germanNotificationText() =
        assertEquals("Prudii wartet auf neue Mails", app.getString(R.string.instant_waiting_title))

    @Test
    @Config(sdk = [29])
    fun runsOnTheOldestAndroid() = testScope.runTest {
        store.put("a", SyncMode.INSTANT, lastRunAt = now)
        assertNotNull(shadowOf(startService().get()).lastForegroundNotification)
        assertEquals(listOf("a"), client.accounts)
    }
}
