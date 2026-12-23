package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MailtoTest {
    @Test fun allParts() {
        val p = parseMailto("mailto:a@example.test,b@example.test?subject=Gr%C3%BC%C3%9Fe&body=1%0A2&cc=c@example.test")!!
        assertEquals(listOf("a@example.test", "b@example.test"), p.to)
        assertEquals(listOf("c@example.test"), p.cc)
        assertEquals("Grüße", p.subject)
        assertEquals("1\n2", p.body)
    }

    @Test fun plusStaysAPlus() {
        assertEquals("a+b c", parseMailto("mailto:x@example.test?subject=a+b%20c")!!.subject)
        assertEquals(listOf("a+tag@example.test"), parseMailto("mailto:a+tag@example.test")!!.to)
    }

    @Test fun otherFieldsAreSkipped() {
        val p = parseMailto("mailto:a@example.test?attach=/data/x&bcc=d@example.test&Subject=S&in-reply-to=x")!!
        assertEquals(listOf("d@example.test"), p.bcc)
        assertEquals("S", p.subject)
        assertEquals("", p.body)
    }

    @Test fun brokenPercentDoesNotCrash() {
        assertNotNull(parseMailto("mailto:a@example.test?subject=100%&body=%zz%4"))
        assertNotNull(parseMailto("mailto:%E0%A4%A@example.test?subject=%C3"))
    }

    @Test fun lineBreaksNeverEnterTheSubject() {
        assertEquals("a b", parseMailto("mailto:a@example.test?subject=a%0D%0Ab")!!.subject)
    }

    @Test fun anEncodedCommaStaysInItsEntry() {
        assertEquals(listOf("a,b@example.test"), parseMailto("mailto:a%2Cb@example.test")!!.to)
    }

    @Test fun bigListsAreBounded() {
        val p = parseMailto("mailto:" + (1..50_000).joinToString(",") { "a$it@example.test" })!!
        assertEquals(1_000, p.to.size)
    }

    @Test fun notMailto() {
        assertNull(parseMailto("https://example.test"))
        assertNull(parseMailto(""))
        assertEquals(listOf("a@example.test"), parseMailto("MAILTO:a@example.test")!!.to)
        assertEquals(emptyList<String>(), parseMailto("mailto:")!!.to)
    }
}
