package com.prudii.mail.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThreadKeyTest {
    private val none: (String) -> String? = { null }

    @Test fun threadByReferences() {
        // The reply arrives before the original.
        val reply = threadKey(null, listOf("<orig@example.test>"), "<orig@example.test>", "<reply@example.test>", none)
        val original = threadKey(null, emptyList(), null, "<orig@example.test>", none)
        assertEquals(original, reply)
        // A reply to an old mail without references takes the key that mail has.
        val known = mapOf("<old@example.test>" to "<root@example.test>")
        assertEquals("<root@example.test>", threadKey(null, emptyList(), "<old@example.test>", "<new@example.test>") { known[it] })
        // The youngest known reference wins.
        val keys = mapOf("<a@example.test>" to "A", "<b@example.test>" to "B")
        assertEquals("B", threadKey(null, listOf("<a@example.test>", "<b@example.test>"), null, "<c@example.test>") { keys[it] })
    }

    @Test fun serverIdComesFirst() {
        assertEquals("T1", threadKey("T1", listOf("<a@example.test>"), "<a@example.test>", "<b@example.test>") { "other" })
    }

    @Test fun threadNeverBySubject() {
        val one = threadKey(null, emptyList(), null, "<one@example.test>", none)
        val two = threadKey(null, emptyList(), null, "<two@example.test>", none)
        assertNotEquals(one, two)
    }

    @Test fun nothingToGoByGivesNull() {
        assertNull(threadKey(null, emptyList(), null, null, none))
    }

    @Test fun inReplyToWithoutReferences() {
        assertEquals("<p@example.test>", threadKey(null, emptyList(), "<p@example.test>", "<c@example.test>", none))
    }

    @Test fun headerNames() {
        assertEquals(true, "list-unsubscribe" in MAIL_HEADERS && "authentication-results" in MAIL_HEADERS && "list-id" in MAIL_HEADERS)
    }

    @Test fun headersAreCut() {
        val cut = limitHeaders(mapOf("X-Mailer" to "m".repeat(300), "authentication-results" to "a".repeat(5000), "subject" to "x", "list-id" to "  "))
        assertEquals(200, cut.getValue("x-mailer").length)
        assertEquals(4000, cut.getValue("authentication-results").length)
        assertEquals(setOf("x-mailer", "authentication-results"), cut.keys)
    }
}
