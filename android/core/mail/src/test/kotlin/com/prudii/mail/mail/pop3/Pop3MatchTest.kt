package com.prudii.mail.mail.pop3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Pop3MatchTest {
    private fun c(key: Long, id: String?, date: Long?, sha: String? = "s$key") = MatchCandidate(key, id, date, sha)

    @Test fun oneFit() {
        val all = listOf(c(1, "<a>", 10), c(2, "<b>", 10), c(3, "<a>", 20))
        assertEquals(HeaderMatch.One(1), matchHeaders("<a>", 10, all, emptySet()))
    }

    @Test fun noFit() {
        val all = listOf(c(1, "<a>", 10))
        assertEquals(HeaderMatch.None, matchHeaders("<a>", 11, all, emptySet()))
        assertEquals(HeaderMatch.None, matchHeaders("<b>", 10, all, emptySet()))
        assertEquals(HeaderMatch.None, matchHeaders("<a>", null, all, emptySet()))
    }

    @Test fun sameIdAndDateNeedTheSource() {
        val all = listOf(c(1, "<a>", 10), c(2, "<a>", 10))
        assertEquals(HeaderMatch.NeedsSource, matchHeaders("<a>", 10, all, emptySet()))
        // Also when one of the two is taken: the answer must not depend on the order.
        assertEquals(HeaderMatch.NeedsSource, matchHeaders("<a>", 10, all, setOf(1L)))
    }

    @Test fun noMessageIdNeedsTheSource() {
        val all = listOf(c(1, null, 10))
        assertEquals(HeaderMatch.NeedsSource, matchHeaders(null, 10, all, emptySet()))
        assertEquals(HeaderMatch.None, matchHeaders(null, 11, all, emptySet()))
    }

    @Test fun claimedOneIsNotGivenTwice() {
        val all = listOf(c(1, "<a>", 10))
        assertEquals(HeaderMatch.None, matchHeaders("<a>", 10, all, setOf(1L)))
    }

    @Test fun sourceDecides() {
        val all = listOf(c(1, "<a>", 10, "x"), c(2, "<a>", 10, "y"))
        assertEquals(2L, matchSource("y", all, emptySet()))
        assertNull(matchSource("z", all, emptySet()))
        assertNull(matchSource("y", all, setOf(2L)))
    }

    @Test fun identicalCopiesTakeTurns() {
        val all = listOf(c(5, null, 10, "x"), c(4, null, 10, "x"))
        assertEquals(4L, matchSource("x", all, emptySet()))
        assertEquals(5L, matchSource("x", all, setOf(4L)))
    }
}
