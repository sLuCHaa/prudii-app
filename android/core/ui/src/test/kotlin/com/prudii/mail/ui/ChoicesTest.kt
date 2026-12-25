package com.prudii.mail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class ChoicesTest {
    @get:Rule val compose = createComposeRule()

    private var chosen by mutableStateOf(0)
    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private fun show(font: Float = 1f, reduced: Boolean = false, width: Dp = 400.dp, content: @Composable () -> Unit) = compose.setContent {
        PrudiiTheme(DarkMode.LIGHT) {
            CompositionLocalProvider(LocalDensity provides Density(1f, font), LocalReducedMotion provides reduced) {
                Box(Modifier.width(width).testTag("around")) { content() }
            }
        }
    }

    private val heights = listOf(0 to "Compact", 1 to "Medium", 2 to "Spacious")

    private fun top(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot().top

    @Test
    fun choices_beside_each_other() {
        show { Segments(heights, chosen, "Row height") { chosen = it } }
        compose.onNodeWithContentDescription("Row height").assertExists()
        for ((_, text) in heights) compose.onNodeWithText(text).assert(radio).assertHeightIsAtLeast(48.dp)
        assertEquals(top("Compact"), top("Spacious"))
        compose.onNodeWithText("Spacious").assertIsNotSelected().performClick()
        compose.onNodeWithText("Spacious").assertIsSelected()
        compose.onNodeWithText("Compact").assertIsNotSelected()
    }

    @Test
    fun with_a_large_font_they_stand_below_each_other() {
        show(font = 2f) { Segments(heights, chosen, "Row height") { chosen = it } }
        assertTrue(top("Compact") + 48.dp <= top("Medium"))
        assertTrue(top("Medium") + 48.dp <= top("Spacious"))
        for ((_, text) in heights) compose.onNodeWithText(text).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun they_do_so_too_when_a_word_does_not_fit() {
        show(width = 180.dp) { Segments(heights, chosen, "Row height") { chosen = it } }
        assertTrue(top("Compact") < top("Medium"))
    }

    private val fetch = listOf(
        Option(0, "At once", "Needs a connection all the time", tag = "Suggested"),
        Option(1, "Every 15 minutes"),
        Option(2, "By hand", "Only when you open the app"),
    )

    @Test
    fun choices_below_each_other() {
        show { OptionList(fetch, chosen) { chosen = it } }
        compose.onNodeWithText("At once").assert(radio).assertIsSelected()
        compose.onNodeWithText("Suggested").assertIsSelected() // read together with its title
        compose.onNodeWithText("By hand").assertHeightIsAtLeast(60.dp).performClick()
        compose.onNodeWithText("By hand").assertIsSelected()
        compose.onNodeWithText("At once").assertIsNotSelected()
    }

    /** How often the ground of the choice was seen between two choices. */
    private fun grounds(reduced: Boolean): Int {
        val rows = List(3) { Option(it, "$it") }
        show(reduced = reduced) { OptionList(rows, chosen) { chosen = it } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val ground = LightScheme.primaryContainer.toArgb()
        chosen = 2
        // In the middle of the second row, which is neither where it comes from nor where it goes.
        val between = List(40) {
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("around").captureToImage().toPixelMap()[200, 90].toArgb() == ground
        }.count { it }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(ground, compose.onNodeWithTag("around").captureToImage().toPixelMap()[200, 150].toArgb())
        return between
    }

    @Test
    fun the_ground_moves_to_the_choice() = assertTrue(grounds(reduced = false) > 0)

    @Test
    fun with_reduced_motion_it_takes_no_way() = assertEquals(0, grounds(reduced = true))

    @Test
    fun colours_have_names() {
        val colors = List(7) { ColorChoice(Color(0xFF3B82F6), "Colour ${it + 1}") }
        show { ColorCircles(colors, chosen) { chosen = it } }
        compose.onNodeWithContentDescription("Colour 1").assert(radio).assertIsSelected()
        compose.onNodeWithContentDescription("Colour 7").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        assertEquals(6, chosen)
        val first = compose.onNodeWithContentDescription("Colour 2").getUnclippedBoundsInRoot()
        val below = compose.onNodeWithContentDescription("Colour 7").getUnclippedBoundsInRoot()
        assertEquals(first.left, below.left)
        assertTrue(below.top >= first.bottom)
    }
}
