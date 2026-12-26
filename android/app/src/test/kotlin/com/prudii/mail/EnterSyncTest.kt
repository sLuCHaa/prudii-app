package com.prudii.mail

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnterSyncTest {
    @Test
    fun startFetches() = assertTrue(EnterSync().entered(1_000, hasNetwork = true))

    @Test
    fun turnOfDeviceDoesNot() {
        val s = EnterSync()
        assertTrue(s.entered(1_000, true))
        s.stopped(changingConfiguration = true)
        assertFalse(s.entered(100_000, true))
    }

    @Test
    fun returnFromBackgroundFetchesAgain() {
        val s = EnterSync()
        assertTrue(s.entered(1_000, true))
        s.stopped(false)
        assertTrue(s.entered(60_000, true))
    }

    @Test
    fun quickReturnIsLockedForSeconds() {
        val s = EnterSync(3_000)
        assertTrue(s.entered(1_000, true))
        s.stopped(false)
        assertFalse(s.entered(2_000, true))
        s.stopped(false)
        assertTrue(s.entered(4_000, true))
    }

    @Test
    fun noNetworkFetchesNothing() {
        val s = EnterSync()
        assertFalse(s.entered(1_000, false))
        s.stopped(false)
        assertTrue(s.entered(10_000, true))
    }
}
