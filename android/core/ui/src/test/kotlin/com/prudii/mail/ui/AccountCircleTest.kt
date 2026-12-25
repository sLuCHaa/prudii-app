package com.prudii.mail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The circle is drawn while it is drawn, not composed again: its form and its ring as a picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class AccountCircleTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var scheme: ColorScheme
    private val blue = 0xFF3B82F6.toInt()

    /** A 40 dp circle with 10 dp of room around it; one pixel is one dp. */
    private fun shot(direction: LayoutDirection = LayoutDirection.Ltr, selected: Boolean = false, problem: Boolean = false): PixelMap {
        compose.setContent {
            PrudiiTheme(DarkMode.LIGHT) {
                scheme = MaterialTheme.colorScheme
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(Modifier.testTag("around").padding(10.dp)) { AccountCircle("Ann", 0x3B82F6, 40.dp, problem, selected) }
                }
            }
        }
        return compose.onNodeWithTag("around").captureToImage().toPixelMap()
    }

    @Test
    fun a_circle_is_round_at_its_corners_and_has_no_ring() {
        val seen = shot()
        assertEquals(blue, seen[30, 40].toArgb())
        // The corner of the square lies outside of the circle.
        assertNotEquals(blue, seen[10 + 5, 10 + 5].toArgb())
        // Where a ring would be.
        assertNotEquals(scheme.primary.toArgb(), seen[7, 30].toArgb())
    }

    @Test
    fun a_selected_circle_has_tighter_corners_and_a_ring_in_the_primary_colour() {
        val seen = shot(selected = true)
        assertEquals(blue, seen[10 + 5, 10 + 5].toArgb())
        assertEquals(scheme.primary.toArgb(), seen[7, 30].toArgb())
        assertEquals(scheme.primary.toArgb(), seen[53, 30].toArgb())
        assertEquals(scheme.primary.toArgb(), seen[30, 7].toArgb())
        // The ring stands apart: between it and the circle the ground shows.
        assertNotEquals(scheme.primary.toArgb(), seen[9, 30].toArgb())
    }

    @Test
    fun the_dot_of_a_problem_sits_at_the_end_of_the_line() {
        val ltr = shot(problem = true)
        assertEquals(scheme.error.toArgb(), ltr[10 + 40 + 1 - 6, 10 + 5].toArgb())
        assertNotEquals(scheme.error.toArgb(), ltr[10 + 6, 10 + 5].toArgb())
    }

    @Test
    fun from_right_to_left_the_dot_sits_at_the_left() {
        val rtl = shot(LayoutDirection.Rtl, problem = true)
        assertEquals(scheme.error.toArgb(), rtl[10 + 6, 10 + 5].toArgb())
        assertNotEquals(scheme.error.toArgb(), rtl[10 + 40 + 1 - 6, 10 + 5].toArgb())
    }
}
