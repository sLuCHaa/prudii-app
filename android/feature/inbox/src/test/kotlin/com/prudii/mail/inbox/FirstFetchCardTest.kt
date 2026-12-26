package com.prudii.mail.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun fetch(id: String, phase: FetchPhase, mails: Int = 0) =
    FirstFetch(id, phase, foldersDone = 0, folders = 3, mails = mails, folder = null, pop3 = false)

class FirstFetchCardTest {
    @Test fun noAccountsNoCard() {
        assertNull(firstFetchCard(null, emptyList()))
    }

    @Test fun theHeadFollowsTheOrderOfThePhases() {
        val all = listOf(fetch("a", FetchPhase.DONE), fetch("b", FetchPhase.WAITING), fetch("c", FetchPhase.FAILED), fetch("d", FetchPhase.RUNNING))
        assertEquals("d", firstFetchCard(null, all)!!.head.accountId)
        assertEquals("c", firstFetchCard(null, all.filter { it.accountId != "d" })!!.head.accountId)
        assertEquals("b", firstFetchCard(null, all.filter { it.accountId in setOf("a", "b") })!!.head.accountId)
    }

    @Test fun theOrderOfTheAccountsBreaksATie() {
        val all = listOf(fetch("a", FetchPhase.SEARCHING), fetch("b", FetchPhase.RUNNING))
        assertEquals("a", firstFetchCard(null, all)!!.head.accountId)
    }

    @Test fun theHeadStaysWhileItLoads() {
        val first = firstFetchCard(null, listOf(fetch("a", FetchPhase.RUNNING), fetch("b", FetchPhase.WAITING)))!!
        val both = listOf(fetch("a", FetchPhase.RUNNING, 5), fetch("b", FetchPhase.RUNNING, 7))
        assertEquals("a", firstFetchCard(first, both)!!.head.accountId)
        assertEquals("a", firstFetchCard(firstFetchCard(first, both), both.reversed())!!.head.accountId)
        // Once it waits, another may take the head.
        val swapped = listOf(fetch("a", FetchPhase.WAITING), fetch("b", FetchPhase.RUNNING))
        assertEquals("b", firstFetchCard(first, swapped)!!.head.accountId)
    }

    @Test fun nextIsTheFirstOtherAccountThatWaits() {
        val all = listOf(fetch("a", FetchPhase.RUNNING), fetch("b", FetchPhase.FAILED), fetch("c", FetchPhase.WAITING), fetch("d", FetchPhase.WAITING))
        assertEquals("c", firstFetchCard(null, all)!!.next)
        assertNull(firstFetchCard(null, all.take(2))!!.next)
    }

    @Test fun finishedCardsThatWereNeverShownStayAway() {
        assertNull(firstFetchCard(null, listOf(fetch("a", FetchPhase.DONE))))
        val shown = firstFetchCard(null, listOf(fetch("a", FetchPhase.RUNNING)))
        val done = firstFetchCard(shown, listOf(fetch("a", FetchPhase.DONE, 9)))!!
        assertTrue(done.done)
        assertEquals(9, done.mails)
    }

    @Test fun aFailureKeepsTheCardOpen() {
        val card = firstFetchCard(null, listOf(fetch("a", FetchPhase.DONE), fetch("b", FetchPhase.FAILED)))!!
        assertFalse(card.done)
        assertEquals("b", card.head.accountId)
    }
}
