package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyRulesTest {
    private val own = setOf("ich@example.test")

    @Test fun subjects() {
        assertEquals("Re: Termin", replySubject("AW: Termin"))
        assertEquals("Re: Termin", replySubject("Termin"))
        assertEquals("Re: Termin", replySubject("Re: Re: Termin"))
        assertEquals("Re: Termin", replySubject("SV: AW: RE: Termin"))
        assertEquals("Re: Termin", replySubject("re:termin".replace("termin", "Termin")))
        assertEquals("Re: Resümee", replySubject("Resümee"))
        assertEquals("Fwd: X", forwardSubject("Fwd: X"))
        assertEquals("Fwd: X", forwardSubject("WG: Fwd: X"))
        assertEquals("Fwd: X", forwardSubject("X"))
        assertEquals("Fwd: Re: X", forwardSubject("Re: X"))
    }

    @Test fun replyAll() {
        val r = replyRecipients(
            all = true, from = Recipient("sender@example.test", "Mara Klein"), replyTo = emptyList(),
            recipients = listOf("a@example.test", "b@example.test", "ICH@Example.test", "c@example.test", "d@example.test"), own = own,
        )
        assertEquals(listOf("sender@example.test"), r.to.map { it.address })
        assertEquals(listOf("a@example.test", "b@example.test", "c@example.test", "d@example.test"), r.cc.map { it.address })
        val single = replyRecipients(false, Recipient("sender@example.test"), emptyList(), listOf("a@example.test"), own)
        assertEquals(1, single.to.size)
        assertTrue(single.cc.isEmpty())
    }

    @Test fun replyToReplacesTheSender() {
        val r = replyRecipients(true, Recipient("sender@example.test"), listOf("lists@example.test"), listOf("a@example.test", "lists@example.test"), own)
        assertEquals(listOf("lists@example.test"), r.to.map { it.address })
        assertEquals(listOf("sender@example.test", "a@example.test"), r.cc.map { it.address })
    }

    @Test fun replyToOwnMail() {
        val r = replyRecipients(false, Recipient("Ich@example.test"), emptyList(), listOf("a@example.test", "b@example.test"), own)
        assertEquals(listOf("a@example.test", "b@example.test"), r.to.map { it.address })
        assertTrue(r.cc.isEmpty())
    }

    @Test fun replyAllOnlyWithOthers() {
        assertFalse(canReplyAll(Recipient("s@example.test"), emptyList(), listOf("ich@example.test"), own))
        assertTrue(canReplyAll(Recipient("s@example.test"), emptyList(), listOf("ich@example.test", "x@example.test"), own))
        assertFalse(canReplyAll(Recipient("ich@example.test"), emptyList(), listOf("x@example.test"), own))
        assertTrue(canReplyAll(Recipient("ich@example.test"), emptyList(), listOf("x@example.test", "y@example.test"), own))
    }

    @Test fun references() {
        assertEquals(listOf("<a>", "<b>", "<c>"), replyReferences(listOf("<a>", "<b>"), "<b>", "<c>"))
        assertEquals(listOf("<p>", "<c>"), replyReferences(emptyList(), "<p>", "<c>"))
        assertEquals(listOf("<c>"), replyReferences(emptyList(), null, "<c>"))
        assertEquals(listOf("<a>", "<c>"), replyReferences(listOf("<a>", "<c>"), null, "<c>"))
        assertEquals(emptyList<String>(), replyReferences(listOf("<a>"), null, null))
    }

    @Test fun replyToAllKeepsTheSenderInCc() {
        val r = replyRecipients(true, Recipient("mara@example.test"), listOf("list@example.test"), listOf("b@example.test"), setOf("anna@example.test"))
        assertEquals(listOf("list@example.test"), r.to.map { it.address })
        assertEquals(listOf("mara@example.test", "b@example.test"), r.cc.map { it.address })
    }

    @Test fun realSubjectsKeepTheirWords() {
        assertEquals("Re: Vs: Ziele", replySubject("Vs: Ziele"))
        assertEquals("Fwd: TR: Plan", forwardSubject("TR: Plan"))
    }
}
