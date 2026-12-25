package com.prudii.mail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.proto.GMAIL
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.START
import com.prudii.mail.rules.Recipient
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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

    /**
     * Compose's dispatcher for the main thread outlives a test. If a test ends while a run of it is posted, Robolectric
     * drops that run, the dispatcher waits for it forever, and no list of a later test ever gets its mails.
     */
    @Before
    fun wakeTheDispatcher() {
        val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor]!!
        val run = dispatcher.javaClass.getDeclaredField("dispatchCallback").apply { isAccessible = true }.get(dispatcher)
        (run as Choreographer.FrameCallback).doFrame(System.nanoTime())
    }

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
            settle()
            // The settings lie above the mail being written.
            scenario.back()
            settle()
            scenario.back()
            mails(3)
            tapRow(2)
            val mail = mutableListOf(bounds("mail-surface")!!)
            frames(12) { mail += bounds("mail-surface")!! }
            assertEquals("the mail is there in full: $mail", 1, mail.toSet().size)
            settle()
            scenario.gesture { dispatchOnBackStarted(event(0f)) }
            scenario.gesture { dispatchOnBackProgressed(event(1f)) }
            assertEquals("and does not follow the finger", mail.first(), compose.onNodeWithTag("mail-surface").fetchSemanticsNode().boundsInRoot)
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
        val entry = compose.onNodeWithText("Appearance").fetchSemanticsNode().boundsInRoot.center
        freeze()
        scenario.back()
        frames(4)
        assertTrue("still on its way out", bounds(LEAVING) != null)
        // Not "Settings": the menu of the list has that word too. "Appearance" is a row of the settings list.
        compose.onNodeWithText("Appearance").assertDoesNotExist()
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

    /** Puts [count] mails into the inbox of the account "a", the newest first, and waits for their rows. */
    private fun mails(count: Int) {
        runBlocking { put(count) }
        settle()
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Subject 1,", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        settle()
    }

    private suspend fun put(count: Int) {
        val folder = sync.mail.db.folderDao().folders("a").first { it.role == FolderRole.INBOX }
        for (number in 1..count) MailStore(sync.mail.db).putPage(
            folder,
            listOf(
                NewMail(
                    "${1000 + number}", "<n$number@example.test>", null, "Subject $number,", "Mara Klein", "mara@example.test",
                    "me@example.test", START - number * 60_000L, MailFlags(read = false, starred = false), emptyList(), "Text $number", null,
                ),
            ),
        )
    }

    private fun row(number: Int) = compose.onNode(hasContentDescription("Subject $number,", substring = true) and hasClickAction())

    /** Taps the row and waits for the first frame that shows the mail. */
    private fun tapRow(number: Int) {
        freeze()
        row(number).performClick()
        framesUntil { bounds("mail-surface") != null }
    }

    private fun ActivityScenario<MainActivity>.gesture(act: OnBackPressedDispatcher.() -> Unit) {
        onActivity { it.onBackPressedDispatcher.act() }
        frames(2)
    }

    private fun event(progress: Float) = BackEventCompat(progress * 200, 400f, progress, BackEventCompat.EDGE_LEFT)

    @Test
    fun a_row_grows_into_the_reader_and_takes_the_sender_along() = app {
        mails(3)
        val from = row(2).fetchSemanticsNode().boundsInRoot
        tapRow(2)
        val way = mutableListOf(bounds("mail-surface")!!)
        val sender = compose.onAllNodes(hasTestTag("mail-sender") and hasAnyAncestor(hasTestTag("mail-surface")), useUnmergedTree = true)
        val senders = mutableListOf<Float>()
        framesUntil {
            bounds("mail-surface")?.let(way::add)
            sender.fetchSemanticsNodes().forEach { senders += it.positionInRoot.y }
            way.last().height == way[way.size - 2].height && way.size > 20
        }
        assertTrue("from the row $from: ${way.first()}", way.first().height < way.last().height / 2)
        assertTrue("the sender moves: $senders", senders.max() - senders.min() > 20)
        settle()
        compose.onNodeWithTag("subject").assertIsDisplayed()
    }

    @Test
    fun back_gesture_cancel_keeps_mail_open() = app { scenario ->
        mails(3)
        row(2).performClick()
        settle()
        freeze()
        scenario.gesture { dispatchOnBackStarted(event(0f)) }
        scenario.gesture { dispatchOnBackProgressed(event(.8f)) }
        scenario.gesture { dispatchOnBackCancelled() }
        settle()
        compose.onNodeWithTag("subject").assertIsDisplayed()
        row(1).assertDoesNotExist()
        scenario.back()
        settle()
        row(1).assertIsDisplayed()
        scenario.back()
        assertTrue("and nothing is left over", scenario.read { it.isFinishing })
    }

    @Test
    fun rotation_during_open_ends_on_mail() = app { scenario ->
        mails(3)
        tapRow(2)
        frames(4)
        scenario.recreate()
        settle()
        compose.onNodeWithTag("subject").assertIsDisplayed()
        row(1).assertDoesNotExist()
        scenario.back()
        settle()
        row(1).assertIsDisplayed()
    }

    @Test
    fun opening_a_mail_and_back_at_once_ends_on_the_list() = app { scenario ->
        mails(3)
        tapRow(2)
        frames(3)
        scenario.back()
        frames(3)
        settle()
        row(2).assertIsDisplayed()
        assertNull(bounds("mail-surface"))
        compose.onNodeWithTag(FAB).assertIsDisplayed()
    }

    @Test
    fun the_button_goes_when_a_mail_opens_and_comes_back() = app { scenario ->
        mails(3)
        val rest = bounds(FAB)!!
        tapRow(2)
        frames(10)
        assertNull("120 ms", bounds(FAB))
        settle()
        scenario.back()
        settle()
        assertEquals(rest, bounds(FAB))
    }

    @Test
    fun list_keeps_scroll_position_after_back() = app { scenario ->
        mails(60)
        repeat(2) {
            compose.onNodeWithTag("mails").performScrollToIndex(40)
            settle()
        }
        val from = row(40).fetchSemanticsNode().boundsInRoot
        row(40).performClick()
        settle()
        scenario.back()
        settle()
        assertEquals(from, row(40).fetchSemanticsNode().boundsInRoot)
    }
}
