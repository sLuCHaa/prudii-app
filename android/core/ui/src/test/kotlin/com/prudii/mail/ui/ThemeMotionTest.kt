package com.prudii.mail.ui

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The colours cross over when the look changes. */
@RunWith(RobolectricTestRunner::class)
class ThemeMotionTest {
    @get:Rule val compose = createComposeRule()

    private var mode by mutableStateOf(DarkMode.LIGHT)
    private var accent by mutableStateOf(Accent.TERRACOTTA)
    private val accents = mutableListOf<Color>()
    private val grounds = mutableListOf<Color>()
    private var stars = mutableListOf<Color>()

    private fun show() = compose.setContent {
        PrudiiTheme(mode, accent) {
            grounds += MaterialTheme.colorScheme.background
            accents += MaterialTheme.colorScheme.primary
            stars += LocalMailColors.current.star
        }
    }

    /** Frame by frame, and what was set reaches the composition in between. */
    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun the_first_look_is_there_at_once() {
        mode = DarkMode.DARK
        show()
        compose.waitForIdle()
        assertEquals(setOf(DarkScheme.background), grounds.toSet())
    }

    @Test
    fun a_new_look_crosses_over_in_240_ms() {
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        grounds.clear()
        stars.clear()
        compose.runOnUiThread { mode = DarkMode.DARK }
        frames(8)
        assertTrue("under way: $grounds", grounds.last() != LightScheme.background && grounds.last() != DarkScheme.background)
        assertTrue(stars.last() != LightMail.star && stars.last() != DarkMail.star)
        assertTrue("no flash of the new look at the start", grounds.first() != DarkScheme.background)
        // Changed back halfway: it goes on from what is seen.
        val half = grounds.last()
        grounds.clear()
        compose.runOnUiThread { mode = DarkMode.LIGHT }
        frames(2)
        assertEquals("within one frame of it, no jump", half.red, grounds.first().red, .15f)
        frames(17)
        assertEquals(LightScheme.background, grounds.last())
    }

    @Test
    fun a_new_accent_crosses_over_too() {
        show()
        compose.waitForIdle()
        val old = accents.last()
        val new = Accent.TEAL.colors(dark = false)!!.primary
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { accent = Accent.TEAL }
        frames(8)
        assertTrue("under way: ${accents.last()}", accents.last() != old && accents.last() != new)
        frames(17)
        assertEquals(new, accents.last())
    }

    @Test
    fun reduced_motion_changes_the_look_at_once() {
        Settings.Global.putFloat(
            ApplicationProvider.getApplicationContext<Context>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f,
        )
        show()
        compose.waitForIdle()
        grounds.clear()
        compose.runOnUiThread { mode = DarkMode.DARK }
        compose.waitForIdle()
        assertEquals(setOf(DarkScheme.background), grounds.toSet())
    }
}
