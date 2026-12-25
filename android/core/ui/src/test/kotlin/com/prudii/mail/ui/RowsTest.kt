package com.prudii.mail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
class RowsTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var scheme: ColorScheme

    private fun card(direction: LayoutDirection = LayoutDirection.Ltr, content: @Composable RowCardScope.() -> Unit) = compose.setContent {
        PrudiiTheme(DarkMode.DARK) {
            scheme = MaterialTheme.colorScheme
            CompositionLocalProvider(LocalLayoutDirection provides direction) { RowCard(Modifier.testTag("card"), content) }
        }
    }

    private fun has(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun a_row_is_one_button_with_all_its_text() {
        var opened = 0
        card { row("Inbox", "Swipe and order", icon = PrudiiIcons.Inbox) { opened++ } }
        compose.onNodeWithText("Inbox").assert(has(Role.Button)).assertHeightIsAtLeast(60.dp).performClick()
        compose.onNodeWithText("Swipe and order").assert(has(Role.Button))
        assertEquals(1, opened)
    }

    /** The line of the text grows with the font of the device, the circle does not. */
    @Test
    fun the_letter_stays_in_the_middle_of_its_circle_at_every_font_size() {
        var font by mutableStateOf(1f)
        compose.setContent {
            PrudiiTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                    Box(Modifier.testTag("circle")) { AccountCircle("Home", 0xFF000000.toInt(), 40.dp) }
                }
            }
        }
        for (size in listOf(1f, 2f)) {
            font = size
            compose.waitForIdle()
            val seen = compose.onNodeWithTag("circle").captureToImage().toPixelMap()
            // Inside of the circle only the letter is light.
            val rows = (6..33).filter { y -> (14..25).any { x -> seen[x, y].red > .5f } }
            assertTrue("font $size: $rows", (rows.first() + rows.last()) / 2f in 18f..21f)
        }
    }

    @Test
    fun the_row_of_the_page_beside_is_selected() {
        card { row("Inbox", selected = true) {} }
        compose.onNodeWithText("Inbox").assertIsSelected()
    }

    @Test
    fun the_whole_row_is_the_switch() {
        var on by mutableStateOf(false)
        card {
            switchRow("Counter", "On the inbox", on) { on = it }
            switchRow("Locked", null, true, enabled = false) { on = false }
        }
        compose.onNodeWithText("Counter").assert(has(Role.Switch)).assertHeightIsAtLeast(60.dp).assertIsOff().performClick()
        compose.onNodeWithText("Counter").assertIsOn()
        compose.onNodeWithText("Locked").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Counter").assertIsOn()
    }

    /** Where the line in the row of pixels [y] begins and ends. */
    private fun line(y: Int): IntRange? {
        val seen: PixelMap = compose.onNodeWithTag("card").captureToImage().toPixelMap()
        val ground = scheme.card.toArgb()
        val inside = (6 until seen.width - 6).filter { seen[it, y].toArgb() != ground }
        return if (inside.isEmpty()) null else inside.first()..inside.last()
    }

    @Test
    fun the_line_starts_where_the_text_does() {
        card {
            block { Box(Modifier.height(30.dp)) } // 60 with its edges
            row("A", icon = PrudiiIcons.Inbox) {}
            row("B", icon = PrudiiIcons.Inbox) {}
            row("C", leading = { AccountCircle("Ann", 0x3B82F6, 40.dp) }) {}
            row("D", leading = { AccountCircle("Bob", 0x3B82F6, 40.dp) }) {}
        }
        assertEquals(16..383, line(60))
        assertEquals(54..383, line(120))
        assertEquals(16..383, line(180))
        assertEquals(66..383, line(242))
        assertEquals(null, line(30))
    }

    @Test
    fun from_right_to_left_the_line_starts_at_the_right() {
        card(LayoutDirection.Rtl) {
            row("A", icon = PrudiiIcons.Inbox) {}
            row("B", icon = PrudiiIcons.Inbox) {}
        }
        assertEquals(16..345, line(60))
    }

    @Test
    fun what_is_folded_leaves_no_line() {
        card {
            block { Box(Modifier.height(30.dp)) }
            unfold(false) { row("Hidden") {} }
        }
        compose.onNodeWithText("Hidden").assertDoesNotExist()
        compose.onNodeWithTag("card").assertHeightIsAtLeast(60.dp)
        assertEquals(60, compose.onNodeWithTag("card").captureToImage().height)
    }

    @Test
    fun the_label_is_a_heading_beside_its_button() {
        compose.setContent { PrudiiTheme { SectionLabel("Accounts") { Text("Add") } } }
        compose.onNodeWithText("Accounts").assert(isHeading())
        compose.onNodeWithText("Add").assertExists()
    }

    @Test
    fun the_circle_is_silent_and_marks_a_problem() {
        compose.setContent {
            PrudiiTheme(DarkMode.LIGHT) {
                scheme = MaterialTheme.colorScheme
                Box(Modifier.fillMaxWidth().testTag("around").padding(10.dp)) { AccountCircle("Ann Example", 0x3B82F6, 40.dp, problem = true) }
            }
        }
        compose.onNodeWithText("A").assertDoesNotExist()
        val seen = compose.onNodeWithTag("around").captureToImage().toPixelMap()
        assertEquals(scheme.error.toArgb(), seen[45, 15].toArgb())
        assertEquals(0xFF3B82F6.toInt(), seen[20, 40].toArgb())
    }
}
