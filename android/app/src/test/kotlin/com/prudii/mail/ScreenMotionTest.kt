package com.prudii.mail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.proto.GMAIL
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.rules.Recipient
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val FAB = "compose-fab"

/** How the screens of the app change: what is seen on the way, and that the end is always what the navigation holds. */
class ScreenMotionTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun app(test: (ActivityScenario<MainActivity>) -> Unit) {
        addAccount("a", GMAIL) // a kind that can send without more settings
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitForIdle()
            test(it)
        }
    }

    private fun <T> ActivityScenario<MainActivity>.read(what: (MainActivity) -> T): T {
        var result: Result<T>? = null
        onActivity { result = runCatching { what(it) } }
        return result!!.getOrThrow()
    }

    private fun ActivityScenario<MainActivity>.screens() = read { ViewModelProvider(it)[MainViewModel::class.java] }
    private fun ActivityScenario<MainActivity>.back() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

    /** From here on the time stands still between two [frames]. */
    private fun freeze() {
        compose.mainClock.autoAdvance = false
    }

    private fun frames(count: Int, each: (Int) -> Unit = {}) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        each(it)
    }

    /** What the database does takes real time, a frame does not. */
    private fun framesUntil(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done()) {
            assertTrue("it never came", System.nanoTime() < end)
            Thread.sleep(2)
            frames(1)
        }
    }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect? =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.let { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }

    /** Taps "send" as soon as the draft is there, and stops when the screen begins to leave. */
    private fun send(screens: MainViewModel) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("send") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        freeze()
        compose.onNodeWithTag("send").performClick()
        framesUntil { screens.sendNotices.value != null }
    }

    private fun draft(): Long = runBlocking {
        sync.drafts.create(
            DraftEntity(
                accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("to@example.test")), cc = emptyList(), bcc = emptyList(),
                subject = "Plan", text = "Hello", quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
    }

    private fun reduce() = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

    @Test
    fun compose_grows_out_of_the_button() = app {
        val button = bounds(FAB)!!
        freeze()
        compose.onNodeWithTag(FAB).performClick()
        val seen = mutableListOf<Rect>()
        frames(60) { bounds("compose-sheet")?.let(seen::add) }
        val full = seen.last()
        assertTrue("it starts small: ${seen.first()} of $full", seen.first().width < full.width / 2)
        assertTrue("and near the button", seen.first().center.y > full.center.y && seen.first().overlaps(button))
        assertTrue(seen.any { it.width > full.width / 2 && it.width < full.width })
        settle()
        assertEquals(full, bounds("compose-sheet"))
        compose.onNodeWithTag("send").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h800dp-mdpi")
    fun the_list_behind_is_darker_up_to_the_edge() = app { scenario ->
        fun colours() = scenario.read {
            val view = it.window.decorView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            // The edge that the smaller list leaves free, and an empty place in the list.
            picture.getPixel(1, 300) to picture.getPixel(20, 300)
        }
        val (rest, _) = colours()
        val id = draft()
        val screens = scenario.screens()
        freeze()
        scenario.onActivity { screens.openCompose { id } }
        frames(5)
        val (edge, list) = colours()
        assertNotEquals(rest, list)
        assertEquals(list, edge)
    }

    @Test
    fun closing_goes_back_into_the_button() = app { scenario ->
        val button = bounds(FAB)!!
        compose.onNodeWithTag(FAB).performClick()
        settle()
        freeze()
        scenario.back()
        val tops = mutableListOf<Float>()
        frames(60) { bounds("compose-sheet")?.let { tops += it.top } }
        assertTrue("the sheet moves towards the button: $tops", tops.last() > button.top / 2)
        settle()
        assertNull(bounds("compose-sheet"))
        assertEquals(button, bounds(FAB))
    }

    @Test
    fun a_draft_from_elsewhere_rises_without_the_button() = app { scenario ->
        val id = draft()
        val screens = scenario.screens()
        freeze()
        scenario.onActivity { screens.openCompose { id } }
        val seen = mutableListOf<Rect>()
        frames(60) { bounds("compose-sheet")?.let(seen::add) }
        assertEquals("its size never changes", 1, seen.map { it.size }.toSet().size)
        assertTrue("it comes from below", seen.first().top > 0f && seen.last().top == 0f)
    }

    @Test
    fun reduced_motion_has_no_bounds_change() {
        reduce()
        app { scenario ->
            freeze()
            compose.onNodeWithTag(FAB).performClick()
            val sheet = mutableListOf<Rect>()
            frames(30) { bounds("compose-sheet")?.let(sheet::add) }
            assertEquals("the sheet is there at once, in full: $sheet", 1, sheet.toSet().size)
            settle()
            freeze()
            scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openSettings(null) }
            val page = mutableListOf<Rect>()
            // 120 ms and the frames around them.
            frames(12) { bounds(SCREEN)?.let(page::add) }
            assertEquals("no page slides: $page", 1, page.toSet().size)
            assertNull("the cross-fade is over", bounds(LEAVING))
        }
    }

    @Test
    fun rotation_while_compose_opens_ends_on_it() = app { scenario ->
        freeze()
        compose.onNodeWithTag(FAB).performClick()
        frames(6)
        assertTrue(scenario.screens().navigation.top is Screen.Compose)
        scenario.recreate()
        settle()
        compose.onNodeWithTag("send").assertIsDisplayed()
        assertNull(bounds(FAB))
        scenario.back()
        settle()
        compose.onNodeWithTag(FAB).assertIsDisplayed()
    }

    @Test
    fun rotation_while_settings_open_ends_on_them() = app { scenario ->
        freeze()
        val screens = scenario.screens()
        scenario.onActivity { screens.openSettings(null) }
        frames(6)
        scenario.recreate()
        settle()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        assertNull(bounds(FAB))
    }

    @Test
    fun sending_calls_close_once() = app { scenario ->
        val below = draft()
        val sent = draft()
        val screens = scenario.screens()
        scenario.onActivity { screens.openDraft(below) }
        settle()
        scenario.onActivity { screens.openDraft(sent) }
        settle()
        send(screens)
        val tops = mutableListOf<Float>()
        frames(40) { bounds(LEAVING)?.let { tops += it.top } }
        settle()
        // Only the sent draft goes, the one below stays.
        assertEquals(listOf(Screen.Inbox, Screen.Compose(below)), screens.navigation.stack.value)
        val notice = screens.sendNotices.value as SendNotice.Sending
        assertEquals(sent, notice.draftId)
        scenario.onActivity { screens.hideSendNotice(notice) }
        // A second close would have left a second notice.
        assertNull("one notice", screens.sendNotices.value)
        assertTrue("it left upwards: $tops", tops.isNotEmpty() && tops.min() < 0f)
    }

    @Test
    fun a_mail_from_the_button_flies_off_too() = app { scenario ->
        compose.onNodeWithTag(FAB).performClick()
        settle()
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("to@example.test,")
        settle()
        val full = bounds("compose-sheet")!!
        send(scenario.screens())
        val way = mutableListOf<Rect>()
        frames(40) { if (bounds(LEAVING) != null) bounds("compose-sheet")?.let(way::add) }
        settle()
        assertTrue("it left upwards: $way", way.isNotEmpty() && way.minOf { it.top } < -50 * app.resources.displayMetrics.density)
        assertEquals("and did not shrink into the button", 1, way.map { it.size }.toSet().size)
        assertEquals(full.size, way.first().size)
        compose.onNodeWithTag(FAB).assertExists()
    }

    /** A share from another app over a draft that the button opened: that one only lies behind, it does not open or close itself. */
    @Test
    fun a_draft_from_the_button_keeps_still_behind_another_one() = app { scenario ->
        val screens = scenario.screens()
        compose.onNodeWithTag(FAB).performClick()
        settle()
        val above = draft()
        // Where the content of the first draft lies in its own sheet.
        fun inside(screen: String): Float? {
            fun top(tag: String) = compose.onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasTestTag(screen)), useUnmergedTree = true)
                .fetchSemanticsNodes().singleOrNull()?.positionInRoot?.y
            return top("compose-sheet")?.let { sheet -> top("send")?.minus(sheet) }
        }
        val rest = inside(SCREEN)!!
        freeze()
        scenario.onActivity { screens.openIncoming { above } }
        val opening = mutableListOf<Float>()
        frames(30) { inside(LEAVING)?.let(opening::add) }
        settle()
        freeze()
        scenario.onActivity { screens.closeCompose(above) }
        val closing = mutableListOf<Float>()
        frames(30) { inside(SCREEN)?.let(closing::add) }
        settle()
        assertTrue("$rest behind the new one: $opening", opening.size > 3 && opening.all { abs(it - rest) < 1f })
        assertTrue("$rest and back: $closing", closing.size > 3 && closing.all { abs(it - rest) < 1f })
        compose.onNodeWithTag("send").assertIsDisplayed()
    }

    @Test
    fun back_right_after_opening_ends_on_the_list() = app { scenario ->
        freeze()
        compose.onNodeWithTag(FAB).performClick()
        frames(4)
        scenario.back()
        frames(3)
        settle()
        compose.onNodeWithTag(FAB).assertIsDisplayed()
        assertNull(bounds("compose-sheet"))
        assertEquals(listOf(Screen.Inbox), scenario.screens().navigation.stack.value)
        scenario.back()
        assertTrue("nothing left over takes the next back", scenario.read { it.isFinishing })
    }

    @Test
    fun a_leaving_screen_hears_neither_back_nor_taps() = app { scenario ->
        val screens = scenario.screens()
        scenario.onActivity { screens.openSettings(null) }
        settle()
        val entry = compose.onNodeWithText("Notifications").fetchSemanticsNode().boundsInRoot.center
        freeze()
        scenario.back()
        frames(4)
        assertTrue("still on its way out", bounds(LEAVING) != null)
        compose.onNodeWithText("Settings").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(entry) }
        frames(2)
        assertTrue("the touch met it on its way out", bounds(LEAVING) != null)
        assertEquals("and opened nothing", listOf(Screen.Inbox), screens.navigation.stack.value)
        scenario.back()
        assertTrue("this back is for the list", scenario.read { it.isFinishing })
    }

    private fun slide(scenario: ActivityScenario<MainActivity>, move: (MainViewModel) -> Unit): Pair<Float, Float> {
        val screens = scenario.screens()
        freeze()
        scenario.onActivity { move(screens) }
        var coming = 0f
        var going = 0f
        frames(25) {
            bounds(SCREEN)?.let { if (it.left != 0f && coming == 0f) coming = it.left }
            bounds(LEAVING)?.let { if (it.left != 0f) going = it.left }
        }
        settle()
        return coming to going
    }

    @Test
    fun pages_come_from_the_right_and_go_back_to_it() = app { scenario ->
        val (coming, going) = slide(scenario) { it.openSettings(null) }
        assertTrue("$coming $going", coming > 0 && going < 0)
        val (deeper, _) = slide(scenario) { it.openSettings("display") }
        assertTrue("a page of the settings is a place of its own", deeper > 0)
        val (back, away) = slide(scenario) { it.back() }
        assertTrue("$back $away", back < 0 && away > 0)
    }

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun pages_are_mirrored_from_right_to_left() = app { scenario ->
        val (coming, going) = slide(scenario) { it.openSettings(null) }
        assertTrue("$coming $going", coming < 0 && going > 0)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun compose_grows_out_of_the_rail() = app {
        freeze()
        compose.onNodeWithTag("compose-rail").performClick()
        val seen = mutableListOf<Rect>()
        frames(60) { bounds("compose-sheet")?.let(seen::add) }
        assertTrue(seen.first().width < seen.last().width / 2)
        assertNotEquals(seen.first(), seen.last())
    }

    @Test
    fun undo_while_the_mail_flies_off_opens_a_fresh_sheet() = app { scenario ->
        val id = draft()
        val screens = scenario.screens()
        scenario.onActivity { screens.openDraft(id) }
        settle()
        send(screens)
        frames(3)
        assertTrue(bounds(LEAVING) != null)
        scenario.onActivity { screens.undoSend(screens.sendNotices.value as SendNotice.Sending) { ComposeBridge(app, sync).undoSend(it) } }
        framesUntil { screens.navigation.top == Screen.Compose(id) }
        frames(3)
        settle()
        compose.onNodeWithTag("send").assertIsDisplayed()
        assertEquals(listOf(Screen.Inbox, Screen.Compose(id)), screens.navigation.stack.value)
    }

    @Test
    fun a_close_that_ends_under_another_screen_takes_only_the_draft() = app { scenario ->
        val id = draft()
        val screens = scenario.screens()
        scenario.onActivity {
            screens.openDraft(id)
            screens.openAccounts()
            screens.closeCompose(id)
        }
        assertEquals(listOf(Screen.Inbox, Screen.Accounts(null)), screens.navigation.stack.value)
    }

    @Test
    fun a_closed_draft_goes_once_when_it_lies_there_twice() = app { scenario ->
        val id = draft()
        val screens = scenario.screens()
        scenario.onActivity {
            screens.openDraft(id)
            screens.openAccounts()
            screens.openDraft(id)
            screens.closeCompose(id)
        }
        assertEquals(listOf(Screen.Inbox, Screen.Compose(id), Screen.Accounts(null)), screens.navigation.stack.value)
    }

    /** A password page that takes the place of another one: the one that leaves must not open the window to screenshots. */
    @Test
    fun a_password_page_stays_secret_after_the_change() = app { scenario ->
        val secret = { scenario.read { it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 } }
        addAccount("b")
        val screens = scenario.screens()
        scenario.onActivity { screens.signInAgain("a") }
        settle()
        assertTrue(secret())
        scenario.onActivity { screens.signInAgain("b") }
        settle()
        assertTrue(secret())
        scenario.back()
        settle()
        assertFalse(secret())
    }
}
