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

    private val five = 5 * 60_000L

    @Test
    fun fiveMinuteLockHoldsUntilTheEnd() {
        val s = EnterSync()
        assertTrue(s.entered(0, true, five))
        s.stopped(false)
        assertFalse(s.entered(five - 1_000, true, five))
        s.stopped(false)
        assertTrue(s.entered(five, true, five))
    }

    @Test
    fun coldStartAfterAMinuteFetches() {
        val s = EnterSync()
        assertTrue(s.entered(0, true, five))
        s.stopped(false)
        assertTrue(s.entered(60_000, true, five, coldStart = true))
    }

    @Test
    fun coldStartAfterTwoSecondsDoesNot() {
        val s = EnterSync()
        assertTrue(s.entered(0, true, five))
        s.stopped(false)
        assertFalse(s.entered(2_000, true, five, coldStart = true))
    }

    @Test
    fun zeroKeepsTheShortLock() {
        val s = EnterSync()
        assertTrue(s.entered(0, true, 0))
        s.stopped(false)
        assertFalse(s.entered(2_999, true, 0))
        s.stopped(false)
        assertTrue(s.entered(3_000, true, 0))
    }

    @Test
    fun noNetworkSetsNoLock() {
        val s = EnterSync()
        assertTrue(s.entered(0, true, five))
        s.stopped(false)
        assertFalse(s.entered(10_000, false, five))
        s.stopped(false)
        assertTrue(s.entered(five, true, five))
    }

    @Test
    fun clockMovedBackFetches() {
        val s = EnterSync()
        assertTrue(s.entered(1_000_000, true, five))
        s.stopped(false)
        assertTrue(s.entered(10, true, five))
    }
}
