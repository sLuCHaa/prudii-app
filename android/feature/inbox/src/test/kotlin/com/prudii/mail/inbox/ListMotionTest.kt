package com.prudii.mail.inbox

import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.db.OpType
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.hopsWhenSet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val PLAIN = "$PHONE-mdpi"

/** What moves in the list, the menu and the bars at the bottom, with a clock that only the test winds. */
@Config(qualifiers = PLAIN)
class ListMotionTest : LayoutTest() {
    private var ids = emptyMap<String, Long>()
    private lateinit var folderB: com.prudii.mail.data.db.FolderEntity

    private fun mailbox() = seed {
        val folder = twoAccounts().getValue("b").also { folderB = it }
        ids = listOf("Eins", "Zwei", "Drei", "Vier").withIndex().associate { (index, subject) ->
            subject to mail(folder, subject, at("2027-01-15T12:00") - index * 60_000L)
        }
    }

    private fun reduce() = Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

    private fun freeze() {
        compose.mainClock.autoAdvance = false
    }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun frames(count: Int, each: (Int) -> Unit = {}) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        each(it)
    }

    /** The clock only goes on by what the test winds; the database answers in real time. */
    private fun waitUntil(done: () -> Boolean) {
        repeat(600) {
            if (done()) return
            frames(1)
            Thread.sleep(5)
        }
        throw AssertionError("never came: " + compose.onRoot().fetchSemanticsNode().let { n -> generateSequence(listOf(n)) { l -> l.flatMap { it.children }.takeIf { it.isNotEmpty() } }.flatten().mapNotNull { it.config.toString().takeIf { c -> "Text" in c || "ContentDescription" in c }?.take(120) }.toList() })
    }

    private fun top(subject: String) = mail(subject).fetchSemanticsNode().boundsInRoot.top
    private fun there(subject: String) = compose.onAllNodes(hasContentDescription(subject, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun width(tag: String): Float? =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let {
            val (from, to) = it.layoutInfo.coordinates.run { localToRoot(Offset.Zero) to localToRoot(Offset(size.width.toFloat(), 0f)) }
            to.x - from.x
        }

    /** The tops of the row below, once the swiped one has been taken away. The database answers in real time. */
    private fun closingUp(told: String = "Nachricht archiviert", take: () -> Unit = { mail("Zwei").performTouchInput { down(center); repeat(20) { moveBy(Offset(20f, 0f)) }; up() } }): Triple<Float, Float, List<Float>> {
        val below = top("Drei")
        val row = below - top("Zwei")
        take()
        val tops = mutableListOf<Float>()
        var steady = 0
        for (round in 0 until 600) {
            frames(1)
            Thread.sleep(5)
            if (there("Drei")) tops += top("Drei")
            steady = if (tops.isNotEmpty() && tops.last() < below - row + 1) steady + 1 else 0
            if (steady > 10) break
        }
        // The move is written in real time; the database must not be closed under it.
        waitUntil { compose.onAllNodes(hasText(told)).fetchSemanticsNodes().isNotEmpty() }
        return Triple(below, row, tops)
    }

    @Test
    fun the_gap_closes_with_a_spring() {
        mailbox()
        show()
        freeze()
        val (below, row, tops) = closingUp()
        assertEquals("the row comes to the place of the one that went", below - row, tops.last(), 1.5f)
        assertTrue("it is seen on the way: $tops", tops.any { it < below - 3f && it > below - row + 3f })
        assertTrue("it never leaves its way upwards by much: $tops", tops.zipWithNext().all { (a, b) -> b <= a + 2f })
        settle()
        assertEquals(listOf(OpType.MOVE to null), runBlocking { box.ops(ids.getValue("Zwei")) })
    }

    @Test
    fun archiving_from_the_bar_closes_the_gap_as_well() {
        mailbox()
        show()
        hold("Zwei")
        label("Archivieren").assertExists()
        freeze()
        // The bar turns into the title again and the list moves with that; the first row is what the others are measured against.
        val row = top("Zwei") - top("Eins")
        val apart = { top("Drei") - top("Eins") }
        assertEquals(2 * row, apart(), 1.5f)
        label("Archivieren").performClick()
        val way = mutableListOf<Float>()
        var steady = 0
        for (round in 0 until 600) {
            frames(1)
            Thread.sleep(5)
            if (there("Drei") && there("Eins")) way += apart()
            steady = if (way.isNotEmpty() && way.last() < row + 1) steady + 1 else 0
            if (steady > 10) break
        }
        waitUntil { compose.onAllNodes(hasText("Nachricht archiviert")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("the row comes up to the first", row, way.last(), 1.5f)
        assertTrue("it is seen on the way: $way", way.any { it < 2 * row - 3f && it > row + 3f })
        assertTrue("it never leaves its way upwards by much: $way", way.zipWithNext().all { (a, b) -> b <= a + 2f })
        settle()
    }

    /** The widths of the rows of "Eins" while the filter changes: the old list is there as long as it goes away. */
    private fun widthsWhileTheFilterChanges(): Pair<List<Float>, Int> {
        mailbox()
        show()
        freeze()
        text("Ungelesen").performClick()
        val widths = mutableListOf<Float>()
        var leaving = 0
        for (round in 0 until 60) {
            frames(1)
            Thread.sleep(5)
            compose.onAllNodes(hasContentDescription("Eins", substring = true)).fetchSemanticsNodes().forEach { widths += it.boundsInRoot.width }
            if (compose.onAllNodesWithTag(LEAVING_LIST, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) leaving = round + 1
        }
        settle()
        return widths to leaving
    }

    @Test
    fun a_new_filter_comes_in_a_little_smaller_and_the_old_list_goes() {
        val (widths, leaving) = widthsWhileTheFilterChanges()
        assertTrue("the rows are seen: $widths", widths.isNotEmpty())
        val full = widths.max()
        assertTrue("a list that comes in is a little smaller than the one that stays: $widths", widths.any { it < full - 4f })
        assertTrue("the old one is there for a while ($leaving frames)", leaving in 2..40)
    }

    @Test
    fun a_reduced_filter_change_only_fades() {
        reduce()
        val (widths, leaving) = widthsWhileTheFilterChanges()
        assertTrue("the rows are seen: $widths", widths.isNotEmpty())
        assertTrue("no size on the way: $widths", widths.all { it > widths.max() - 1f })
        assertTrue("the old list goes within the time of a fade ($leaving frames)", leaving <= 10)
    }

    private fun leftOfTheList(): Float = mail("Eins").fetchSemanticsNode().boundsInRoot.left

    @Test
    fun the_list_steps_aside_for_the_drawer() {
        mailbox()
        show()
        val base = leftOfTheList()
        openMenu()
        settle()
        assertEquals("28 dp to the end", base + 28f, leftOfTheList(), 1f)
    }

    @Test
    fun a_reduced_drawer_does_not_move_the_list() {
        reduce()
        mailbox()
        show()
        val base = leftOfTheList()
        freeze()
        openMenu()
        val lefts = mutableListOf<Float>()
        frames(30) { lefts += leftOfTheList() }
        settle()
        lefts += leftOfTheList()
        assertTrue("it stays where it is: $lefts", lefts.all { Math.abs(it - base) < .5f })
    }

    @Test
    fun the_entries_of_the_drawer_come_one_after_the_other_unless_reduced() {
        var normal: EntriesMotion? = null
        var reduced: EntriesMotion? = null
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    normal = rememberEntriesMotion(androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed))
                    androidx.compose.runtime.CompositionLocalProvider(com.prudii.mail.ui.LocalReducedMotion provides true) {
                        reduced = rememberEntriesMotion(androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue("with motion there is one", normal != null)
        assertNull("without, the entries are there at once", reduced)
    }

    @Test
    fun a_reduced_gap_closes_at_once() {
        reduce()
        mailbox()
        show()
        freeze()
        val (below, row, tops) = closingUp()
        assertEquals(below - row, tops.last(), 1.5f)
        assertTrue("no way in between: $tops", tops.none { it < below - 3f && it > below - row + 3f })
        settle()
    }

    @Test
    fun new_mail_makes_no_gap() {
        mailbox()
        show()
        freeze()
        seed { mail(folderB, "Neu", at("2027-01-15T13:00")) }
        waitUntil { there("Neu") }
        assertTrue("it came", there("Neu"))
        val at = top("Drei")
        settle()
        assertEquals("the others stand in their new place at once", top("Drei"), at, .5f)
    }

    @Test
    fun the_check_comes_with_a_hop_and_the_star_only_when_set() {
        mailbox()
        show()
        freeze()
        mail("Zwei").performTouchInput { longClick(durationMillis = 500) } // the shortest long press: the hop starts at its end, not 100 ms before
        var biggest = 0f
        val first = mutableListOf<Float>()
        // The spring is shorter now: a frame of 16 ms is too coarse to catch the start, so the clock goes on in small steps.
        repeat(80) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(4)
            width("row-check")?.let { size ->
                if (first.size < 3) first += size
                biggest = maxOf(biggest, size)
            }
        }
        val end = width("row-check")!!
        assertTrue("it starts small: $first, $end", first.first() < end * .8f)
        assertTrue("it swings over: $biggest, $end", biggest > end + .5f)
        settle()
        // Taken out again, it only goes; it does not hop out.
        freeze()
        mail("Zwei").performTouchInput { click() }
        var wider = 0f
        frames(20) { width("row-check")?.let { wider = maxOf(wider, it - end) } }
        assertTrue("going is no hop: $wider", wider < .5f)
        settle()
    }

    @Test
    fun the_star_hops_once_it_is_set_not_when_it_is_there() {
        var on by mutableStateOf(true)
        var owner by mutableStateOf("a")
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { Box(Modifier.size(40.dp).hopsWhenSet(on, owner).testTag("star")) } }
        }
        compose.waitForIdle()
        freeze()
        val sizes = mutableListOf<Float>()
        fun watch(count: Int) = frames(count) { width("star")?.let(sizes::add) }
        watch(10)
        assertTrue("it is there from the start: $sizes", sizes.all { it == 40f })
        sizes.clear()
        compose.runOnUiThread { on = false }
        watch(5)
        compose.runOnUiThread { on = true }
        watch(30)
        assertTrue("set again, it starts half as large: $sizes", sizes.any { it < 24f })
        assertTrue("and swings over: $sizes", sizes.any { it > 40.5f })
        assertEquals(40f, sizes.last(), .5f)
        sizes.clear()
        // Another mail in the same place is another star: it has no hop of its own.
        compose.runOnUiThread { on = false }
        watch(3)
        compose.runOnUiThread { owner = "b"; on = true }
        watch(30)
        assertTrue("another one does not hop: $sizes", sizes.all { it == 40f })
        settle()
    }

    @Test
    fun a_reduced_star_does_not_hop() {
        reduce()
        var on by mutableStateOf(false)
        compose.activityRule.scenario.onActivity { it.setContent { PrudiiTheme { Box(Modifier.size(40.dp).hopsWhenSet(on).testTag("star")) } } }
        compose.waitForIdle()
        freeze()
        compose.runOnUiThread { on = true }
        val sizes = mutableListOf<Float>()
        frames(10) { width("star")?.let(sizes::add) }
        assertTrue("$sizes", sizes.all { it == 40f })
        settle()
    }

    @Test
    fun the_button_makes_way_for_a_bar_below() {
        var below by mutableIntStateOf(0)
        showWithBar { below }
        val rest = button().bottom
        freeze()
        compose.runOnUiThread { below = 200 }
        val way = mutableListOf<Float>()
        frames(40) { way += button().bottom }
        assertEquals("it rises over the bar and 12 dp", rest - 212f, way.last(), 1f)
        assertTrue("on its way", way.any { it < rest - 5f && it > rest - 205f })
        compose.runOnUiThread { below = 0 }
        frames(60)
        assertEquals(rest, button().bottom, 1f)
        settle()
    }

    @Test
    fun a_reduced_button_jumps_over_the_bar() {
        reduce()
        var below by mutableIntStateOf(0)
        showWithBar { below }
        val rest = button().bottom
        freeze()
        compose.runOnUiThread { below = 200 }
        frames(2)
        assertEquals(rest - 212f, button().bottom, 1f)
        settle()
    }

    @Test
    fun the_button_rises_over_a_notice_too() {
        mailbox()
        showWithBar { 0 }
        val rest = button().bottom
        mail("Zwei").performTouchInput { swipeRightFar() }
        waitUntil { compose.onAllNodes(hasText("Nachricht archiviert")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertTrue("it lies above the bar: ${button()}", button().bottom < rest - 50f)
    }

    @Test
    fun a_going_bar_takes_no_tap() {
        mailbox()
        show()
        mail("Zwei").performTouchInput { swipeRightFar() }
        waitUntil { compose.onAllNodes(hasText("Nachricht archiviert")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        freeze()
        mail("Eins").performTouchInput { swipeLeftFar() }
        // The move is written in real time; then one bar comes and the other goes, and the one that goes is only looked at.
        waitUntil { compose.onAllNodesWithTag(LEAVING_NOTICE, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        frames(1)
        val going = compose.onAllNodesWithTag(LEAVING_NOTICE, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        assertEquals("only one can be taken back now", 1, compose.onAllNodes(hasText("Rückgängig")).fetchSemanticsNodes().size)
        compose.onRoot().performTouchInput { click(Offset(going.right - 60f, going.center.y)) }
        // The second move is written to the database in real time; the test waits for it before it ends.
        waitUntil { compose.onAllNodes(hasText("Nachricht in den Papierkorb verschoben")).fetchSemanticsNodes().isNotEmpty() }
        settle()
        assertEquals("the first move stays", listOf(OpType.MOVE to null), runBlocking { box.ops(ids.getValue("Zwei")) })
        assertTrue(runBlocking { box.ops(ids.getValue("Zwei")) }.isNotEmpty())
    }

    private fun TouchInjectionScope.swipeRightFar() {
        down(center)
        repeat(24) { moveBy(Offset(20f, 0f)) }
        up()
    }

    private fun TouchInjectionScope.swipeLeftFar() {
        down(center)
        repeat(24) { moveBy(Offset(-20f, 0f)) }
        up()
    }

    private fun button(): Rect = compose.onNodeWithTag("compose-fab").fetchSemanticsNode().boundsInRoot

    private fun showWithBar(barBelow: () -> Int) {
        model = InboxViewModel(com.prudii.mail.data.MailRepository(db), testActions(db), host, androidx.lifecycle.SavedStateHandle(), { NOW }, { ZONE })
        val (shown, folded) = model to posture
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { MailLayout(shown, folded, onCompose = {}, barBelow = barBelow) } }
        }
        compose.waitForIdle()
    }
}
