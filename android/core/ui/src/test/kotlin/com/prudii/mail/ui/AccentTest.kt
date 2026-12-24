package com.prudii.mail.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentTest {
    @Test
    fun all_accents_have_contrast_light_and_dark() {
        for (accent in Accent.entries.filter { it != Accent.SYSTEM }) {
            for (dark in listOf(false, true)) {
                val c = accent.colors(dark)!!
                val where = "$accent dark=$dark"
                assertTrue("$where text on accent", contrast(c.onPrimary, c.primary) >= MIN_CONTRAST)
                val surface = if (dark) DarkScheme.surface else LightScheme.surface
                assertTrue("$where accent as text on surface", contrast(c.primary, surface) >= MIN_CONTRAST)
                assertTrue("$where text on container", contrast(c.onContainer, c.container) >= MIN_CONTRAST)
                assertTrue("$where accent on container", contrast(c.primary, c.container) >= MIN_CONTRAST)
                val inverse = if (dark) DarkScheme.inverseSurface else LightScheme.inverseSurface
                assertTrue("$where snackbar action", contrast(c.inversePrimary, inverse) >= MIN_CONTRAST)
            }
        }
    }

    @Test
    fun ten_choices_and_the_wallpaper_has_no_colour() {
        assertEquals(10, Accent.entries.size)
        assertNull(Accent.SYSTEM.colors(false))
        assertEquals(0xB4522E, Accent.TERRACOTTA.rgb)
    }

    @Test
    fun terracotta_keeps_the_design_colours() {
        assertEquals(LightScheme.primary, Accent.TERRACOTTA.colors(false)!!.primary)
        assertEquals(DarkScheme.primary, Accent.TERRACOTTA.colors(true)!!.primary)
        assertEquals(LightScheme.primaryContainer, Accent.TERRACOTTA.colors(false)!!.container)
    }

    @Test
    fun row_heights() {
        assertEquals(listOf(74, 82, 94), Density.entries.map { it.rowDp })
        assertEquals(listOf(100, 115, 130, 150), MailTextSize.entries.map { it.percent })
    }
}
