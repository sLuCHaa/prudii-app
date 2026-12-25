package com.prudii.mail.inbox

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailFilter
import com.prudii.mail.ui.MAIL_SENDER
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.afterMailMotion
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val FULL_WIDTH = 400f
private const val FULL_HEIGHT = 800f
private const val PLAIN = "$PHONE-mdpi"

/** A row grows into its mail and the mail goes back into it: what is seen on the way, and what the end is. */
class MailMotionTest : LayoutTest() {
    private fun mailbox(count: Int = 4) = seed {
        val folder = twoAccounts().getValue("a")
        for (number in 1..count) mail(folder, "Mail $number,", text = "Inhalt $number", from = "Mara Klein")
    }

    /** Shows it and waits for the rows, which the database brings. */
    private fun ready() {
        show()
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Mara Klein", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun freeze() {
        compose.mainClock.autoAdvance = false
    }

    private fun frames(count: Int, each: (Int) -> Unit = {}) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        each(it)
    }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** As it is seen, with the layers around it. */
    private fun seen(tag: String): Rect? =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.let {
            val (from, to) = it.layoutInfo.coordinates.run { localToRoot(Offset.Zero) to localToRoot(Offset(size.width.toFloat(), size.height.toFloat())) }
            Rect(from, to)
        }

    private fun row(subject: String) = mail(subject).fetchSemanticsNode().boundsInRoot
    private fun near(a: Rect, b: Rect, by: Float = 3f) =
        abs(a.left - b.left) < by && abs(a.top - b.top) < by && abs(a.right - b.right) < by && abs(a.bottom - b.bottom) < by

    private fun gesture(act: OnBackPressedDispatcher.() -> Unit) {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.act() }
        frames(2)
    }

    private fun OnBackPressedDispatcher.start(edge: Int = BackEventCompat.EDGE_LEFT) = dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, edge))
    private fun OnBackPressedDispatcher.move(progress: Float, edge: Int = BackEventCompat.EDGE_LEFT) =
        dispatchOnBackProgressed(BackEventCompat(progress * 200, 400f, progress, edge))

    private fun click(subject: String) {
        mail(subject).performClick()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun the_row_grows_into_the_mail_and_back() {
        mailbox()
        ready()
        val from = row("Mail 3,")
        freeze()
        click("Mail 3,")
        val way = mutableListOf<Rect>()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("it starts at the row $from: ${way.first()}", way.first().height < from.height * 2 && way.first().overlaps(from))
        assertTrue("in between", way.any { it.height > FULL_HEIGHT * .3f && it.height < FULL_HEIGHT * .9f })
        assertTrue("$way", near(way.last(), Rect(0f, 0f, FULL_WIDTH, FULL_HEIGHT)))
        settle()
        title("Mail 3,").assertIsDisplayed()
        freeze()
        back0()
        way.clear()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("it starts at its place: ${way.first()}", way.first().height > FULL_HEIGHT * .8f)
        assertTrue("it ends at the row $from: ${way.last()}", near(way.last(), from, 14f))
        settle()
        assertFalse(there(MAIL_SURFACE))
        assertEquals(from, row("Mail 3,"))
    }

    /** Without waiting for the end, unlike [back]. */
    private fun back0() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test
    @Config(qualifiers = PLAIN)
    fun the_sender_travels_with_it() {
        mailbox()
        ready()
        val from = row("Mail 3,")
        freeze()
        click("Mail 3,")
        val tops = mutableListOf<Float>()
        frames(60) { sender()?.let { tops += it.top } }
        assertTrue("from the row $from: $tops", tops.first() > from.top - 60)
        assertTrue("on the way: $tops", tops.any { it < tops.first() - 20 && it > tops.last() + 20 })
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun the_covered_list_is_not_there_for_anyone() {
        mailbox()
        ready()
        freeze()
        click("Mail 3,")
        frames(4)
        assertTrue("at once, not only at the end", there(LIST_COVERED))
        mail("Mail 2,").assertDoesNotExist()
        settle()
        mail("Mail 2,").assertDoesNotExist()
        // The mail takes the touches.
        compose.onRoot().performTouchInput { click(Offset(200f, 700f)) }
        compose.waitForIdle()
        assertEquals(3L, model.openMail.value?.id)
        back()
        assertFalse(there(LIST_COVERED))
        mail("Mail 2,").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun the_keyboard_does_not_reach_the_covered_list() {
        mailbox()
        ready()
        // How many buttons come before the first mail is not the point here.
        val onAMail = isFocused() and hasContentDescription("Mail ", substring = true)
        for (step in 1..30) {
            press(Key.Tab)
            if (compose.onAllNodes(onAMail).fetchSemanticsNodes().isNotEmpty()) break
        }
        compose.onNode(onAMail).assertIsDisplayed()
        press(Key.Enter)
        val opened = model.openMail.value?.id
        assertNotNull(opened)
        var blank = 0
        // What the list has is hidden from the tests as well, so it shows only in what a key does.
        repeat(20) {
            press(Key.Tab)
            if (compose.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) {
                blank++
                press(Key.Enter)
            }
            assertEquals(opened, model.openMail.value?.id)
        }
        assertTrue("steps to nowhere: $blank", blank <= 1)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun press(key: Key, times: Int = 1) = repeat(times) {
        compose.onRoot().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w400dp-h800dp-port-mdpi")
    fun from_right_to_left_it_is_the_same() {
        mailbox()
        ready()
        val from = row("Mail 3,")
        freeze()
        click("Mail 3,")
        val way = mutableListOf<Rect>()
        val senders = mutableListOf<Rect>()
        frames(60) {
            seen(MAIL_SURFACE)?.let(way::add)
            sender()?.let(senders::add)
        }
        assertTrue("$way", near(way.first(), from, 14f) && near(way.last(), Rect(0f, 0f, FULL_WIDTH, FULL_HEIGHT)))
        assertTrue("the name stays on its side: $senders", senders.isNotEmpty() && senders.all { it.right > FULL_WIDTH * .7f })
        settle()
        freeze()
        gesture { start() }
        gesture { move(1f) }
        assertEquals("the finger has no reading direction", 22f, seen(MAIL_SURFACE)!!.center.x - FULL_WIDTH / 2, 1f)
    }

    private fun sender() = compose.onAllNodes(hasTestTag(MAIL_SENDER) and hasAnyAncestor(hasTestTag(MAIL_SURFACE)), useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()?.boundsInRoot

    @Test
    @Config(qualifiers = PLAIN)
    fun back_gesture_shows_the_list_and_cancel_keeps_the_mail_open() {
        mailbox()
        ready()
        mail("Mail 3,").tap()
        freeze()
        gesture { start() }
        gesture { move(.5f) }
        val half = seen(MAIL_SURFACE)!!
        assertEquals("half way to 90 %", FULL_WIDTH * .95f, half.width, 1f)
        assertEquals("away from the left edge", 11f, half.center.x - FULL_WIDTH / 2, 1f)
        gesture { move(1f) }
        val far = seen(MAIL_SURFACE)!!
        assertEquals(FULL_WIDTH * .9f, far.width, 1f)
        assertEquals(22f, far.center.x - FULL_WIDTH / 2, 1f)
        gesture { dispatchOnBackCancelled() }
        frames(3)
        assertTrue("it springs back", seen(MAIL_SURFACE)!!.width < FULL_WIDTH)
        settle()
        assertTrue(near(seen(MAIL_SURFACE)!!, Rect(0f, 0f, FULL_WIDTH, FULL_HEIGHT), 1f))
        assertEquals(3L, model.openMail.value?.id)
        mail("Mail 2,").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun back_gesture_from_the_right_moves_to_the_left() {
        mailbox()
        ready()
        mail("Mail 3,").tap()
        freeze()
        gesture { start(BackEventCompat.EDGE_RIGHT) }
        gesture { move(1f, BackEventCompat.EDGE_RIGHT) }
        assertEquals(-22f, seen(MAIL_SURFACE)!!.center.x - FULL_WIDTH / 2, 1f)
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun a_released_gesture_goes_on_from_where_the_mail_is() {
        mailbox()
        ready()
        val row = row("Mail 3,")
        mail("Mail 3,").tap()
        freeze()
        gesture { start() }
        gesture { move(1f) }
        val held = seen(MAIL_SURFACE)!!
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        val way = mutableListOf<Rect>()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("from $held on: ${way.take(3)}", near(way.first(), held, 30f))
        assertTrue("never larger again: $way", way.zipWithNext().all { (a, b) -> b.height <= a.height + 1f })
        assertTrue("into the row $row: ${way.last()}", near(way.last(), row, 14f))
        settle()
        assertNull(model.openMail.value)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = PLAIN)
    fun the_list_is_drawn_only_while_it_can_be_seen() {
        mailbox()
        ready()
        fun edge(): Int {
            var colour = 0
            compose.activityRule.scenario.onActivity {
                val view = it.window.decorView
                val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(picture))
                colour = picture.getPixel(1, 400)
            }
            return colour
        }
        val rest = edge()
        mail("Mail 3,").tap()
        assertEquals("the mail is there up to the edge", rest, edge())
        freeze()
        gesture { start() }
        gesture { move(1f) }
        assertNotEquals("the darker list looks out", rest, edge())
        gesture { dispatchOnBackCancelled() }
        settle()
        assertEquals(rest, edge())
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun back_right_after_opening_ends_on_the_list() {
        mailbox()
        ready()
        val from = row("Mail 3,")
        freeze()
        click("Mail 3,")
        frames(5)
        back0()
        frames(3)
        settle()
        assertFalse(there(MAIL_SURFACE))
        assertEquals(from, row("Mail 3,"))
        compose.activityRule.scenario.onActivity { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun closing_in_the_middle_of_opening_goes_back_instead_of_jumping() {
        mailbox()
        ready()
        freeze()
        click("Mail 3,")
        frames(6)
        val before = seen(MAIL_SURFACE)
        assertNotNull(before)
        back0()
        val way = mutableListOf<Rect>()
        frames(40) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("it is still there the next frames: ${way.size}", way.size > 3)
        // No frame is further from the one before than the movement of a few frames.
        way.zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", abs(a.height - b.height) < FULL_HEIGHT * .5f) }
        settle()
        assertFalse(there(MAIL_SURFACE))
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun list_keeps_scroll_position_after_back() {
        mailbox(200)
        ready()
        repeat(2) {
            list().performScrollToIndex(120)
            compose.waitForIdle()
        }
        val from = row("Mail 121,")
        mail("Mail 121,").tap()
        back()
        assertEquals(from, row("Mail 121,"))
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun a_mail_without_a_row_only_fades() {
        mailbox(200)
        ready()
        freeze()
        compose.runOnUiThread { model.openMail(180) }
        val way = mutableListOf<Rect>()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("$way", way.size > 20 && way.all { it.width >= FULL_WIDTH * .97f - 1 })
        assertTrue("it comes up to its size: $way", way.first().width < FULL_WIDTH - 5)
        settle()
        title("Mail 180,").assertIsDisplayed()
    }

    /** Opening it marks it as read, and the filter takes it out of the list. */
    @Test
    @Config(qualifiers = PLAIN)
    fun a_row_that_goes_while_its_mail_opens_does_not_stop_it() {
        mailbox()
        ready()
        model.setFilter(MailFilter.UNREAD)
        compose.waitForIdle()
        freeze()
        click("Mail 3,")
        val way = mutableListOf<Rect>()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("from the row: $way", way.first().height < FULL_HEIGHT / 3)
        assertTrue("$way", way.zipWithNext().all { (a, b) -> b.height >= a.height - 2f && b.height - a.height < FULL_HEIGHT / 3 })
        settle()
        title("Mail 3,").assertIsDisplayed()
        back()
        assertFalse(there(MAIL_SURFACE))
        mail("Mail 3,").assertDoesNotExist()
        mail("Mail 2,").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun after_the_next_mail_it_closes_into_that_row() {
        mailbox()
        ready()
        val next = row("Mail 4,")
        mail("Mail 1,").tap()
        compose.runOnUiThread { model.openMail(4) }
        compose.waitForIdle()
        freeze()
        back0()
        val way = mutableListOf<Rect>()
        frames(60) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("from its place: $way", way.first().height > FULL_HEIGHT * .8f)
        assertTrue("into $next: ${way.last()}", near(way.last(), next, 14f))
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun rotation_during_open_ends_on_mail() {
        mailbox()
        ready()
        freeze()
        click("Mail 3,")
        frames(5)
        compose.mainClock.autoAdvance = true
        turn(ACROSS)
        title("Mail 3,").assertIsDisplayed()
        mail("Mail 2,").assertIsDisplayed()
        assertFalse("side by side nothing grows", there(MAIL_SURFACE))
        turn(PHONE)
        title("Mail 3,").assertIsDisplayed()
        mail("Mail 2,").assertDoesNotExist()
        back()
        mail("Mail 2,").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun reduced_motion_only_fades() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        mailbox()
        ready()
        freeze()
        click("Mail 3,")
        val way = mutableListOf<Rect>()
        frames(12) { seen(MAIL_SURFACE)?.let(way::add) }
        assertTrue("$way", way.isNotEmpty() && way.all { it == Rect(0f, 0f, FULL_WIDTH, FULL_HEIGHT) })
        gesture { start() }
        gesture { move(1f) }
        assertEquals("no peek", FULL_WIDTH, seen(MAIL_SURFACE)!!.width)
        gesture { onBackPressed() }
        frames(12)
        assertFalse("the fade is over", there(MAIL_SURFACE))
        mail("Mail 3,").assertIsDisplayed()
    }

    private var pageReady by mutableStateOf(false)

    /** Nothing moves around this page, as next to the list. Its rise tells whether it is there: 6 dp below, then at its place. */
    private fun page(): () -> Float {
        freeze()
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { Box(Modifier.afterMailMotion(pageReady).testTag("page").size(50.dp)) } }
        }
        frames(2)
        return { seen("page")!!.top }
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun page_waits_until_it_is_ready() {
        val top = page()
        frames(20)
        assertEquals("not ready yet", 6f, top(), .1f)
        compose.runOnUiThread { pageReady = true }
        frames(5)
        assertTrue("on its way: ${top()}", top() > 0f && top() < 6f)
        frames(10)
        assertEquals(0f, top(), .1f)
        settle()
    }

    @Test
    @Config(qualifiers = PLAIN)
    fun page_shows_after_the_time_limit() {
        val top = page()
        frames(44) // about 740 ms with the two before
        assertEquals("still waiting", 6f, top(), .1f)
        frames(18)
        assertEquals("there without ever being ready", 0f, top(), .1f)
        settle()
    }

    /** The window gets another size without a new activity, as when a tablet is unfolded. */
    @Test
    @Config(qualifiers = PLAIN)
    fun the_scroll_place_of_the_mail_stays_from_one_pane_to_two() {
        seed { mail(twoAccounts().getValue("a"), "Lang,", text = (1..400).joinToString("\n") { "Zeile $it" }) }
        ready()
        mail("Lang,").tap()
        val text = compose.onNode(hasTestTag(MAIL_TEXT))
        text.performScrollToIndex(2)
        compose.waitForIdle()
        title("Lang,").assertDoesNotExist()
        turn(ACROSS)
        title("Lang,").assertDoesNotExist()
        turn(PHONE)
        title("Lang,").assertDoesNotExist()
        compose.onNode(hasTestTag(MAIL_TEXT)).assertIsDisplayed()
    }
}
