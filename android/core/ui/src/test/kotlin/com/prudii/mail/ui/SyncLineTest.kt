package com.prudii.mail.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the line of a fetch comes, what it says at the end, and when it goes. */
class SyncLineTest {
    private val line = SyncLine()
    private val rest = SyncRun(ended = 4, arrived = 7, last = SyncEnd.OK)
    private val asked = rest.copy(running = true, asked = true)
    private val quiet = rest.copy(running = true)

    private fun ok(new: Int) = rest.copy(ended = 5, arrived = 7 + new)
    private fun take(at: Long, vararg runs: Pair<String, SyncRun>) = line.take(mapOf(*runs), at)
    private fun phases(vararg order: String = arrayOf("a", "b")) = line.segments(order.toList()).map { it.id to it.phase }

    @Test
    fun whatWasBeforeIsNotTold() {
        take(0, "a" to rest)
        assertTrue(phases().isEmpty())
        assertNull(line.chip("a"))
        assertEquals(0, line.arrivals)
        assertNull(nextChange(line.entries.values, 0))
    }

    @Test
    fun askedForItIsThereAtOnceAndEndsFull() {
        take(0, "a" to rest)
        take(10, "a" to asked)
        assertEquals(listOf("a" to SyncPhase.RUNNING), phases())
        assertTrue(line.turns)

        take(900, "a" to ok(0))
        assertEquals(listOf("a" to SyncPhase.DONE), phases())
        assertEquals("the tick", 0, line.chip("a"))
        assertEquals(0, line.arrivals)

        take(900 + LINGER_MILLIS, "a" to ok(0))
        assertTrue(phases().isEmpty())
        assertEquals(0, line.chip("a"))
        take(900 + CHIP_MILLIS, "a" to ok(0))
        assertNull(line.chip("a"))
        assertNull("rests", nextChange(line.entries.values, 900 + CHIP_MILLIS))
    }

    @Test
    fun aShortQuietFetchOnlyTellsNewMail() {
        take(0, "a" to rest, "b" to rest)
        take(10, "a" to quiet, "b" to quiet)
        assertEquals(REVEAL_MILLIS, nextChange(line.entries.values, 10))
        take(300, "a" to ok(3), "b" to ok(0))
        assertTrue(phases().isEmpty())
        assertEquals(3, line.chip("a"))
        assertNull(line.chip("b"))
        assertEquals(3, line.newMails)
        assertEquals(1, line.arrivals)
    }

    @Test
    fun aLongQuietFetchIsShown() {
        take(0, "a" to rest)
        take(10, "a" to quiet)
        assertTrue(phases().isEmpty())
        take(10 + REVEAL_MILLIS, "a" to quiet)
        assertEquals(listOf("a" to SyncPhase.RUNNING), phases())
    }

    @Test
    fun aFetchBetweenTwoLooksIsNotLost() {
        take(0, "a" to rest)
        take(10, "a" to ok(2))
        assertEquals(2, line.chip("a"))
    }

    @Test
    fun readyAccountsStayLitWhileOthersRun() {
        take(0, "a" to rest, "b" to rest)
        take(10, "a" to asked, "b" to asked)
        take(500, "a" to ok(0), "b" to asked)
        take(9_000, "a" to ok(0), "b" to asked)
        assertEquals(listOf("b" to SyncPhase.RUNNING, "a" to SyncPhase.DONE), phases("b", "a"))
        take(9_100, "a" to ok(0), "b" to ok(0))
        assertEquals(2, phases().size)
        take(9_100 + LINGER_MILLIS, "a" to ok(0), "b" to ok(0))
        assertTrue(phases().isEmpty())
    }

    @Test
    fun troubleIsAlwaysShownAndHasNoTick() {
        take(0, "a" to rest)
        take(10, "a" to quiet)
        take(60, "a" to rest.copy(ended = 5, last = SyncEnd.TROUBLE))
        assertEquals(listOf("a" to SyncPhase.FAILED), phases())
        assertNull(line.chip("a"))
    }

    @Test
    fun aFetchThatWasGivenUpClaimsNothing() {
        take(0, "a" to rest)
        take(10, "a" to asked)
        take(500, "a" to rest)
        assertTrue(phases().isEmpty())
        assertNull(line.chip("a"))
        assertEquals(0, line.arrivals)
    }

    @Test
    fun theNextFetchCountsFromAnew() {
        take(0, "a" to rest)
        take(10, "a" to asked)
        take(100, "a" to ok(3))
        take(200, "a" to ok(3).copy(running = true, asked = true))
        assertNull(line.chip("a"))
        take(300, "a" to SyncRun(ended = 6, arrived = 11, last = SyncEnd.OK))
        assertEquals(1, line.chip("a"))
        assertEquals(2, line.arrivals)
    }
}
