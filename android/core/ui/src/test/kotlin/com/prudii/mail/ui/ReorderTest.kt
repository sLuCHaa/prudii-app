package com.prudii.mail.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class ReorderTest {
    @get:Rule val compose = createComposeRule()

    private var source by mutableStateOf(listOf("a", "b", "c", "d"))
    private val done = mutableListOf<List<String>>()
    private lateinit var state: ReorderState<String>
    private var heights = mapOf<String, Int>()
    private var started = 0
    private var clicked = 0
    private var scrolled: () -> Int = { 0 }

    private val felt = mutableListOf<HapticFeedbackType>()
    private val haptic = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            felt += hapticFeedbackType
        }
    }

    private val labels = ReorderLabels("Move", "Move up", "Move down") { place, count -> "$place of $count" }

    /** Rows of 60 dp below each other, a handle of 48 dp at their start. */
    private fun show(reduced: Boolean = false, window: Int? = null, holding: Boolean = false) {
        compose.setContent {
            PrudiiTheme(DarkMode.LIGHT) {
                CompositionLocalProvider(LocalReducedMotion provides reduced, LocalHapticFeedback provides haptic) {
                    val scroll = rememberScrollState()
                    scrolled = { scroll.value }
                    state = rememberReorder(source, { it }, scroll) { done += it }
                    Column(Modifier.width(400.dp).then(if (window != null) Modifier.height(window.dp).verticalScroll(scroll) else Modifier)) {
                        for (item in state.items) key(item) {
                            Row(
                                Modifier.reorderItem(state, item)
                                    .then(if (holding) Modifier.reorderLongPress(state, item) { started++ } else Modifier)
                                    .clickable { clicked++ }.testTag(item).width(400.dp).height((heights[item] ?: 60).dp),
                            ) { Box(Modifier.size(48.dp).reorderHandle(state, item, labels).testTag("grip $item")) }
                        }
                    }
                }
            }
        }
    }

    private fun top(item: String) = compose.onNodeWithTag(item).getUnclippedBoundsInRoot().top.value

    private fun grip(item: String) = compose.onNodeWithTag("grip $item")

    private fun drag(item: String, by: Float) {
        grip(item).performTouchInput { down(center) }
        move(item, by)
    }

    /** In small steps, as a finger does. */
    private fun move(item: String, by: Float) {
        repeat(10) { grip(item).performTouchInput { moveBy(Offset(0f, by / 10)) } }
    }

    private fun drop(item: String) = grip(item).performTouchInput { up() }

    // ---- where an entry belongs ----

    private val tops = listOf(0f, 100f, 148f, 248f)
    private val unequal = listOf(100f, 48f, 100f, 60f)

    @Test
    fun an_entry_takes_a_place_when_its_edge_passes_the_middle_of_that_place() {
        assertEquals(0, targetIndex(tops, unequal, 0, centre = 79f, slack = 6f)) // its end at 129, the middle is 124
        assertEquals(1, targetIndex(tops, unequal, 0, centre = 81f, slack = 6f))
        assertEquals(1, targetIndex(tops, unequal, 1, centre = 80f, slack = 6f)) // its start at 56, the middle is 50
        assertEquals(0, targetIndex(tops, unequal, 1, centre = 67f, slack = 6f))
    }

    @Test
    fun a_quick_finger_passes_several_places_up_to_the_first_and_last() {
        assertEquals(3, targetIndex(tops, unequal, 0, centre = 900f, slack = 6f))
        assertEquals(0, targetIndex(tops, unequal, 3, centre = -900f, slack = 6f))
        assertEquals(2, targetIndex(tops, unequal, 0, centre = 160f, slack = 6f))
        assertEquals(0, targetIndex(listOf(0f), listOf(60f), 0, centre = 500f, slack = 6f))
    }

    @Test
    fun a_trembling_finger_does_not_swap_back_and_forth() {
        // 60 high each: from place 0 the change to place 1 is at 66, from place 1 back at 54.
        val same = List(3) { 60f }
        val slots = listOf(0f, 60f, 120f)
        for (centre in 55..65) {
            assertEquals(0, targetIndex(slots, same, 0, centre.toFloat(), 6f))
            assertEquals(1, targetIndex(slots, same, 1, centre.toFloat(), 6f))
        }
    }

    // ---- with the finger ----

    @Test
    fun it_reports_once_when_the_entry_is_put_down() {
        show()
        drag("a", 130f)
        compose.waitForIdle()
        assertEquals(listOf("b", "c", "a", "d"), state.items)
        assertEquals(emptyList<Any>(), done)
        drop("a")
        compose.waitForIdle()
        assertEquals(listOf(listOf("b", "c", "a", "d")), done)
        assertEquals(120f, top("a"), .5f)
        assertEquals(0, clicked)
    }

    @Test
    fun nothing_is_reported_when_it_goes_back_to_its_place() {
        show()
        drag("b", 100f)
        move("b", -100f)
        drop("b")
        compose.waitForIdle()
        assertEquals(source, state.items)
        assertEquals(emptyList<Any>(), done)
    }

    @Test
    fun a_broken_gesture_puts_everything_back() {
        show()
        drag("a", 130f)
        grip("a").performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(source, state.items)
        assertEquals(0f, top("a"), .5f)
        assertEquals(60f, top("b"), .5f)
        assertEquals(emptyList<Any>(), done)
    }

    @Test
    fun rows_of_any_height_reach_the_first_and_the_last_place() {
        heights = mapOf("a" to 180, "d" to 48)
        show()
        drag("a", 300f)
        drop("a")
        compose.waitForIdle()
        assertEquals(listOf("b", "c", "d", "a"), state.items)
        drag("d", -300f)
        drop("d")
        compose.waitForIdle()
        assertEquals(listOf("d", "b", "c", "a"), state.items)
    }

    @Test
    fun it_goes_no_more_than_14_dp_beyond_the_list() {
        show()
        drag("a", 700f)
        compose.waitForIdle()
        val end = compose.onNodeWithTag("a").getUnclippedBoundsInRoot().bottom.value
        assertTrue("$end", end in 245f..254.7f) // 240 and up to 14, and .6 because it is 2 % larger
        move("a", -1400f)
        compose.waitForIdle()
        assertTrue("${top("a")}", top("a") in -14.7f..-5f)
    }

    @Test
    fun it_stays_under_the_finger() {
        show()
        drag("a", 95f)
        compose.waitForIdle()
        assertEquals(95f - .6f, top("a"), .3f)
    }

    /** Where [item] is in every frame until all is at rest. */
    private fun frames(item: String): List<Float> = List(60) { compose.mainClock.advanceTimeByFrame(); top(item) }

    @Test
    fun the_others_glide_and_the_entry_settles_without_a_jump() {
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        grip("a").performTouchInput { down(center) }
        grip("a").performTouchInput { moveBy(Offset(0f, 45f)) }
        val neighbour = frames("b")
        assertTrue("$neighbour", neighbour.count { it in 2f..58f } > 5)
        assertTrue(neighbour.zipWithNext().all { (from, to) -> abs(to - from) < 15f })
        assertEquals(0f, neighbour.last(), .5f)
        drop("a")
        val settling = frames("a")
        assertTrue("$settling", settling.first() in 43f..50f && settling.count { it in 46f..59f } > 3)
        assertEquals(60f, settling.last(), .5f)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun nothing_glides_with_reduced_motion() {
        show(reduced = true)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        grip("a").performTouchInput { down(center) }
        grip("a").performTouchInput { moveBy(Offset(0f, 45f)) }
        assertEquals(emptyList<Float>(), frames("b").filter { it in 1f..59f })
        drop("a")
        assertEquals(emptyList<Float>(), frames("a").filter { it in 46f..59f })
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun the_list_scrolls_at_its_edge() {
        source = List(12) { "$it" }
        show(window = 300)
        drag("0", 260f)
        compose.waitUntil(20_000) { scrolled() == 12 * 60 - 300 }
        compose.waitForIdle()
        drop("0")
        compose.waitForIdle()
        assertEquals("0", done.single().last())
        assertEquals(240f, top("0"), .5f)
        drag("0", -260f)
        compose.waitUntil(20_000) { scrolled() == 0 }
        compose.waitForIdle()
        drop("0")
        compose.waitForIdle()
        assertEquals("0", done.last().first())
    }

    @Test
    fun taking_an_entry_at_the_edge_does_not_scroll_yet() {
        source = List(12) { "$it" }
        show(window = 300)
        drag("4", 5f)
        compose.waitForIdle()
        assertEquals(0, scrolled())
        move("4", 15f)
        compose.waitUntil(20_000) { scrolled() > 0 }
        drop("4")
    }

    @Test
    fun it_is_felt_when_it_lifts_passes_a_place_and_is_put_down() {
        show()
        drag("a", 130f)
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick), felt)
        drop("a")
        assertEquals(HapticFeedbackType.GestureEnd, felt.last())
        assertEquals(4, felt.size)
    }

    // ---- the source ----

    @Test
    fun a_late_source_does_not_bring_the_old_order_back() {
        show()
        drag("a", 50f)
        drop("a")
        compose.waitForIdle()
        source = listOf("a", "b", "c", "d", "e") // something else changed, the order is not saved yet
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c", "d", "e"), state.items)
        source = listOf("b", "a", "c", "d", "e")
        compose.waitForIdle()
        source = listOf("a", "b", "c", "d", "e") // now it is the wish of somebody else
        compose.waitForIdle()
        assertEquals(source, state.items)
    }

    @Test
    fun the_first_of_two_orders_arrives_after_the_second_was_made() {
        show()
        drag("a", 50f)
        drop("a")
        compose.waitForIdle()
        drag("d", -50f)
        drop("d")
        compose.waitForIdle()
        val last = listOf("b", "a", "d", "c")
        source = done.first()
        compose.waitForIdle()
        assertEquals(last, state.items)
        source = done.last()
        compose.waitForIdle()
        assertEquals(last, state.items)
    }

    @Test
    fun a_new_entry_does_not_disturb_the_finger() {
        show()
        drag("a", 95f)
        source = listOf("new", "a", "b", "c", "d")
        compose.waitForIdle()
        assertEquals(95f - .6f, top("a"), .3f)
        move("a", 65f)
        drop("a")
        compose.waitForIdle()
        assertEquals(1, done.size)
        assertEquals(source.toSet(), done.single().toSet())
        assertTrue(done.single().indexOf("a") > done.single().indexOf("b"))
    }

    @Test
    fun an_entry_that_disappears_ends_the_drag() {
        show()
        drag("a", 95f)
        source = listOf("b", "c", "d")
        compose.waitForIdle()
        assertEquals(source, state.items)
        assertEquals(null, state.dragged)
        assertEquals(emptyList<Any>(), done)
        compose.onRoot().performTouchInput { up() }
        drag("b", 50f)
        assertEquals("b", state.dragged)
        drop("b")
    }

    // ---- without a finger ----

    @Test
    fun the_arrow_keys_move_the_entry_and_the_focus_stays_with_it() {
        show()
        grip("b").requestFocus()
        grip("b").performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        assertEquals(listOf("a", "c", "b", "d"), done.last())
        grip("b").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.DirectionUp) }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c", "d"), done.last())
        assertEquals(0f, top("b"), .5f)
        grip("b").assertIsFocused()
        assertEquals(3, done.size)
    }

    private fun actions(item: String) = grip(item).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun spoken(item: String) = grip(item).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun a_screen_reader_moves_it_and_hears_the_new_place() {
        show()
        assertEquals(listOf("Move down"), actions("a").map { it.label })
        assertEquals(listOf("Move up"), actions("d").map { it.label })
        assertEquals("2 of 4", spoken("b"))
        compose.runOnIdle { assertTrue(actions("b").single { it.label == "Move up" }.action()) }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c", "d"), done.single())
        assertEquals("1 of 4", spoken("b"))
    }

    // ---- holding ----

    @Test
    fun holding_lifts_the_entry_and_opens_nothing() {
        show(holding = true)
        compose.onNodeWithTag("a").performTouchInput { down(center); advanceEventTime(350); move() }
        compose.waitForIdle()
        compose.onNodeWithTag("a").performTouchInput { up() }
        assertEquals(0 to 1, started to clicked)
        compose.onNodeWithTag("a").performTouchInput { down(center); advanceEventTime(400); move() }
        compose.waitForIdle()
        assertEquals("a", state.dragged)
        compose.onNodeWithTag("a").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1 to 1, started to clicked)
        assertEquals(null, state.dragged)
        compose.onNodeWithTag("a").performClick()
        assertEquals(2, clicked)
    }

    @Test
    fun a_held_entry_can_be_dragged_at_once() {
        show(holding = true)
        compose.onNodeWithTag("a").performTouchInput { down(center); advanceEventTime(400); move(); repeat(10) { moveBy(Offset(0f, 13f)) }; up() }
        compose.waitForIdle()
        assertEquals(listOf("b", "c", "a", "d"), done.single())
    }

    @Test
    fun before_it_is_lifted_the_list_scrolls() {
        source = List(12) { "$it" }
        show(window = 300, holding = true)
        compose.onNodeWithTag("3").performTouchInput {
            down(center); advanceEventTime(100); repeat(10) { moveBy(Offset(0f, -10f)) }; advanceEventTime(500); move(); up()
        }
        compose.waitForIdle()
        assertEquals(0, started)
        assertTrue(scrolled() > 50)
    }
}
