package com.prudii.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanNameTest {
    @Test fun aLongNameKeepsItsEnding() {
        val out = cleanName("a".repeat(300) + ".pdf")
        assertEquals(120, out.length)
        assertTrue(out.endsWith(".pdf"))
    }

    @Test fun shortNamesStayAndBadOnesBecomeFile() {
        assertEquals("a.txt", cleanName("a.txt"))
        assertEquals("file", cleanName("/\\"))
    }
}
