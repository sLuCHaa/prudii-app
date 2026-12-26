package com.prudii.mail.sync

import android.os.PowerManager
import android.provider.Settings
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
class SamsungBatteryTest : SyncTestBase() {
    @Test
    fun onlySamsungIsSamsung() {
        assertTrue(SamsungBattery.isSamsung("samsung"))
        assertTrue(SamsungBattery.isSamsung("Samsung"))
        assertFalse(SamsungBattery.isSamsung("Google"))
        assertFalse(SamsungBattery.isSamsung(""))
    }

    @Test
    fun neverSleepingIntentOpensTheList() {
        val intent = SamsungBattery.neverSleepingIntent()
        assertEquals("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY", intent.action)
        assertEquals("com.samsung.android.lool", intent.`package`)
        assertEquals(2, intent.getIntExtra("activity_type", -1))
    }

    @Test
    fun fallbackIntentOpensTheAppInfo() {
        val intent = SamsungBattery.fallbackIntent("com.example")
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:com.example", intent.dataString)
    }

    @Test
    fun gapsOverThreeIntervalsAndOneHourCount() {
        assertTrue(wasPaused(START, START + 61 * MIN, 5))
        assertFalse(wasPaused(START, START + 59 * MIN, 5))
        assertFalse(wasPaused(START, START + 60 * MIN, 5))
        assertFalse(wasPaused(START, START + 150 * MIN, 60))
        assertTrue(wasPaused(START, START + 181 * MIN, 60))
        assertFalse("clock moved back", wasPaused(START, START - 500 * MIN, 5))
    }

    @Test
    fun onlyScheduledAccountsCanBePaused() = testScope.runTest {
        assertNull(core.pausedSince(0))
        store.put("never", SyncMode.EVERY_5)
        store.put("manual", SyncMode.MANUAL, lastRunAt = START - 600 * MIN)
        store.put("hourly", SyncMode.EVERY_60, lastRunAt = START - 150 * MIN)
        assertNull(core.pausedSince(0))
        store.put("late", SyncMode.EVERY_5, lastRunAt = START - 61 * MIN)
        assertEquals(START - 61 * MIN, core.pausedSince(0))
        assertNull("known or explained gap", core.pausedSince(START - 59 * MIN))
        store.put("longer", SyncMode.EVERY_5, lastRunAt = START - 70 * MIN)
        assertEquals("since then, none was fetched", START - 61 * MIN, core.pausedSince(0))
    }

    @Test
    fun ownPausesAreNotTheDevicesFault() = testScope.runTest {
        store.put("login", SyncMode.EVERY_5)
        store.put("hold", SyncMode.EVERY_5)
        syncer.onSync = { id ->
            if (id == "login") SyncResult.NeedsLogin else SyncResult.RetryLater(now + 60 * MIN)
        }
        core.runner.runDue(SyncTrigger.ALARM)
        advanceTimeBy(65 * MIN)
        assertNull(core.pausedSince(0))
        advanceTimeBy(60 * MIN)
        assertEquals("since the end of the own break", START + 60 * MIN, core.pausedSince(0))
    }

    private fun powerSave(on: Boolean) =
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(on)

    @Test
    fun noPauseIsToldAfterPowerSave() = testScope.runTest {
        core.settings.slowerInPowerSave = true
        store.put("a", SyncMode.EVERY_5, lastRunAt = START - 100 * MIN)
        powerSave(true)
        assertNull("slowed on purpose", core.pausedSince(0))
        powerSave(false)
        assertNull("the slow time does not count", core.pausedSince(0))
        advanceTimeBy(30 * MIN)
        assertNull(core.pausedSince(0))
        advanceTimeBy(40 * MIN)
        assertEquals("a real gap after it does", START, core.pausedSince(0))
    }
}
