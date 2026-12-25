package com.prudii.mail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PageTest {
    @get:Rule val compose = createComposeRule()

    private fun page(onBack: (() -> Unit)? = {}) = compose.setContent {
        PrudiiTheme(DarkMode.LIGHT) {
            SettingsPane("Reading", onBack, "Back", Modifier.testTag("page"), foot = { Text("Foot") }) {
                Box(Modifier.fillMaxWidth().height(1500.dp))
                Text("End")
            }
        }
    }

    /** Whether something dark stands in the bar right of the arrow. */
    private fun titleSeen(): Boolean {
        val seen: PixelMap = compose.onNodeWithTag("page").captureToImage().toPixelMap()
        return (60 until 200).any { x -> (5 until 50).any { y -> seen[x, y].luminance() < .2f } }
    }

    @Test
    fun the_title_comes_into_the_bar_when_the_page_is_scrolled() {
        page()
        assertFalse(titleSeen())
        compose.onNodeWithText("End").performScrollTo()
        compose.waitForIdle()
        assertTrue(titleSeen())
    }

    @Test
    fun the_title_fades_over_30_dp_after_the_first_14() {
        assertEquals(listOf(0f, 0f, .5f, 1f, 1f), listOf(0f, 14f, 29f, 44f, 900f).map(::titleInBar))
    }

    @Test
    fun the_title_is_read_once_and_as_a_heading() {
        page()
        compose.onAllNodes(hasText("Reading"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Reading").assert(isHeading())
    }

    @Test
    fun the_arrow_goes_back_and_the_foot_stays() {
        var back = 0
        page { back++ }
        compose.onNodeWithContentDescription("Back").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        assertEquals(1, back)
        assertTrue(compose.onNodeWithText("Foot").getUnclippedBoundsInRoot().bottom <= 800.dp)
    }

    @Test
    fun without_a_way_back_there_is_no_arrow() {
        page(onBack = null)
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1000dp-h800dp-mdpi")
    fun a_wide_page_is_640_dp_in_the_middle() {
        page()
        compose.onNodeWithText("End").assertLeftPositionInRootIsEqualTo((180 + 28).dp)
    }

    @Test
    fun buttons_say_what_they_are() {
        var clicks = 0
        compose.setContent {
            PrudiiTheme {
                Column {
                    MainButton("Save", { clicks++ })
                    QuietButton("Search", { clicks++ }, enabled = false)
                    DangerButton("Delete", { clicks++ })
                }
            }
        }
        for (name in listOf("Save", "Search", "Delete")) {
            compose.onNodeWithText(name).assertHeightIsAtLeast(50.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        }
        compose.onNodeWithText("Search").assertIsNotEnabled()
        assertEquals(2, clicks)
    }

    /** The heights of what unfolds, frame by frame. */
    private fun unfolding(reduced: Boolean): List<Float> {
        var open by mutableStateOf(false)
        compose.setContent {
            PrudiiTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    Column(Modifier.testTag("around")) { Unfold(open) { Box(Modifier.fillMaxWidth().height(200.dp)) } }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        open = true
        val seen = List(60) {
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("around").getUnclippedBoundsInRoot().height.value
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return seen
    }

    @Test
    fun unfolding_takes_its_way() {
        val seen = unfolding(reduced = false)
        assertTrue(seen.any { it > 5f && it < 195f })
        assertEquals(200f, seen.last(), 1f)
    }

    @Test
    fun with_reduced_motion_it_is_there_at_once() {
        assertTrue(unfolding(reduced = true).all { it == 0f || it == 200f })
    }
}
