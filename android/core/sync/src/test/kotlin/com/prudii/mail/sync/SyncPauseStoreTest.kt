package com.prudii.mail.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPauseStoreTest : SyncTestBase() {
    private val pauses get() = SyncPauseStore(app)

    @Test
    fun pausesSurviveANewInstance() {
        pauses.pauseForLogin("a", version = 0)
        pauses.hold("b", START + 10 * MIN, START, version = 0)

        assertTrue(pauses.needsLogin("a"))
        assertFalse(pauses.needsLogin("b"))
        assertTrue(pauses.isOnHold("b", START + 10 * MIN - 1))
        assertFalse(pauses.isOnHold("b", START + 10 * MIN))
    }

    @Test
    fun loginChangedClearsBoth() {
        pauses.pauseForLogin("a", version = 0)
        pauses.hold("a", START + 10 * MIN, START, version = 0)
        pauses.loginChanged("a")
        assertFalse(pauses.needsLogin("a"))
        assertFalse(pauses.isOnHold("a", START))
    }

    @Test
    fun theFirstRefusalTellsSinceWhen() {
        var now = START
        val pauses = SyncPauseStore(app, { now })
        assertNull(pauses.loginSince("a"))
        pauses.pauseForLogin("a", version = 0)
        now += 10 * MIN
        pauses.pauseForLogin("a", version = 0)
        assertEquals(START, SyncPauseStore(app).loginSince("a"))

        pauses.loginChanged("a")
        assertNull(pauses.loginSince("a"))
        pauses.pauseForLogin("a", version = 1)
        assertEquals(START + 10 * MIN, pauses.loginSince("a"))
    }

    @Test
    fun holdEndsWhenTheClockIsMovedBack() {
        pauses.hold("a", START + 10 * MIN, START, version = 0)
        assertFalse(pauses.isOnHold("a", START - 24 * 60 * MIN))
    }
}
