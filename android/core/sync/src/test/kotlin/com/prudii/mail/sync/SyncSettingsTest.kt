package com.prudii.mail.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SyncSettingsTest : SyncTestBase() {
    private val settings get() = SyncSettings(app)

    @Test
    fun defaultsAreTheBehaviourOfToday() {
        assertFalse(settings.coreFoldersOnly)
        assertEquals(6, settings.restHours)
        assertEquals(15, settings.extraMinutes)
        assertEquals(0, settings.returnMinutes)
        assertFalse(settings.slowerInPowerSave)
    }

    @Test
    fun keepsEachAllowedValue() {
        settings.coreFoldersOnly = true
        settings.slowerInPowerSave = true
        for (h in SyncSettings.REST_HOURS) {
            settings.restHours = h
            assertEquals(h, settings.restHours)
        }
        for (m in SyncSettings.EXTRA_MINUTES) {
            settings.extraMinutes = m
            assertEquals(m, settings.extraMinutes)
        }
        for (m in SyncSettings.RETURN_MINUTES) {
            settings.returnMinutes = m
            assertEquals(m, settings.returnMinutes)
        }
        assertEquals(true, settings.coreFoldersOnly)
        assertEquals(true, settings.slowerInPowerSave)
    }

    @Test
    fun anUnknownValueIsTheDefault() {
        settings.extraMinutes = 7
        settings.restHours = 5
        settings.returnMinutes = 2
        assertEquals(15, settings.extraMinutes)
        assertEquals(6, settings.restHours)
        assertEquals(0, settings.returnMinutes)
    }
}
