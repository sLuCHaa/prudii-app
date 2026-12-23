package com.prudii.mail.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallDetailsTest {
    @Test fun aChipWithACommaInTheNameComesBackAsOneAddress() {
        val entry = RecipientEntry("\"Muster, Erika\" <erika@example.test>")
        assertEquals(1, entry.chips.size)
        entry.edit(0)
        assertEquals(0, entry.chips.size)
        // typed again, it is the same one chip, not two
        val again = RecipientEntry(entry.input)
        assertEquals(1, again.chips.size)
        assertEquals("Muster, Erika", again.chips[0].name)
    }

    @Test fun videoByTypeOrByEnding() {
        assertTrue(looksLikeVideo("video/mp4", "a"))
        assertTrue(looksLikeVideo("application/octet-stream", "Clip.MOV"))
        assertTrue(looksLikeVideo("", "a.mp4"))
        assertFalse(looksLikeVideo("application/pdf", "a.mp4"))
        assertFalse(looksLikeVideo("application/octet-stream", "a.pdf"))
    }
}
