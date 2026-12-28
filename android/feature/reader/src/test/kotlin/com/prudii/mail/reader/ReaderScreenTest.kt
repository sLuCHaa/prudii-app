package com.prudii.mail.reader

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.ScamReason
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiTheme
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val PHONE = "w400dp-h800dp-port"
private const val SMALL_TABLET = "w700dp-h900dp-port"
private const val TABLET = "w1000dp-h800dp-land"
private const val DESKTOP = "w1280dp-h800dp-land"

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class ReaderScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val host = FakeHost()
    private val dispatcher = UnconfinedTestDispatcher()
    private val log = mutableListOf<String>()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun actions(back: Boolean = true, readOnly: Boolean = false) = ReaderActions(
        if (back) ({ log += "back" }) else null,
        { log += "star $it" }, { log += "unread" }, { log += "move $it" }, { log += "spam" }, { log += "delete" },
        { log += "previous" }, { log += "next" },
        { log += "reply" }, { log += "replyAll" }, { log += "forward" }, readOnly,
    )

    private fun show(font: Float = 1f, back: Boolean = true, readOnly: Boolean = false) {
        val model = ReaderViewModel(host, 1, SavedStateHandle(), dispatcher)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                PrudiiTheme { ReaderScreen(model, actions(back, readOnly)) }
            }
        }
    }

    private fun text(t: String) = compose.onNodeWithText(t)

    private fun basics() {
        text("Betreff 1").assertIsDisplayed()
        text("Anna").assertIsDisplayed()
        text("Hallo Welt").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        compose.onNodeWithContentDescription("More").assertIsDisplayed()
        compose.onNodeWithContentDescription("Star").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun phone() { host.mails.value = mapOf(1L to mail()); show(); basics() }
    @Test @Config(qualifiers = SMALL_TABLET) fun smallTablet() { host.mails.value = mapOf(1L to mail()); show(); basics() }
    @Test @Config(qualifiers = TABLET) fun tablet() { host.mails.value = mapOf(1L to mail()); show(); basics() }
    @Test @Config(qualifiers = DESKTOP) fun desktop() { host.mails.value = mapOf(1L to mail()); show(); basics() }
    @Test @Config(qualifiers = "$PHONE-night") fun dark() { host.mails.value = mapOf(1L to mail()); show(); basics() }
    @Test @Config(qualifiers = PHONE) fun bigFont() { host.mails.value = mapOf(1L to mail()); show(font = 2f); basics() }

    @Test @Config(qualifiers = TABLET) fun noBackButtonNextToTheList() {
        host.mails.value = mapOf(1L to mail())
        show(back = false)
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun back() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), log)
    }

    @Test @Config(qualifiers = PHONE) fun mailDisappears() {
        host.mails.value = mapOf(1L to mail())
        show()
        host.mails.value = emptyMap()
        compose.waitForIdle()
        text("This mail is gone").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun warningBanner() {
        host.mails.value = mapOf(
            1L to mail(level = ScamLevel.WARNING, reasons = listOf(ScamReason("lookalike_domain", mapOf("domain" to "bank-x.example.test", "similar_to" to "bank.example.test")), ScamReason("from_the_future", emptyMap()))),
        )
        show()
        text("Careful: this mail looks like a scam").assertIsDisplayed()
        compose.onNodeWithText("The domain bank-x.example.test looks like bank.example.test", substring = true).assertIsDisplayed()
        // A reason this version does not know still gives a sentence.
        compose.onNodeWithText("This mail looks unusual", substring = true).assertIsDisplayed()
        text("This is fine").performClick()
        assertEquals(listOf(1L), host.allowed)
        text("Move to Spam").performClick()
        assertEquals(listOf("spam"), log)
    }

    @Test @Config(qualifiers = PHONE) fun cautionBanner() {
        host.mails.value = mapOf(1L to mail(level = ScamLevel.CAUTION, reasons = listOf(ScamReason("reply_to_differs", mapOf("domain" to "example.test")))))
        show()
        compose.onNodeWithTag("scam").assertIsDisplayed()
        text("This mail looks unusual").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun noBannerWithoutScam() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.onNodeWithTag("scam").assertDoesNotExist()
        compose.onNodeWithTag("trackerLine").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun attachmentNamesForTalkBack() {
        host.mails.value = mapOf(1L to mail(attachments = listOf(attachment())))
        show()
        text("plan.pdf").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Options for plan.pdf").performClick()
        text("Share").assertIsDisplayed()
        text("Save as…").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun apkShowsWhy() {
        host.mails.value = mapOf(1L to mail(attachments = listOf(attachment("setup.apk", "application/vnd.android.package-archive"))))
        show()
        text("setup.apk").performScrollTo().performClick()
        compose.onNodeWithTag("attState", useUnmergedTree = true).assertTextContains("Installers are never opened", substring = true)
    }

    @Test @Config(qualifiers = PHONE) fun moveOnlyOtherFolders() {
        host.mails.value = mapOf(1L to mail())
        host.folderList.value = listOf(
            FolderRow(10, "a", "Inbox", FolderRole.INBOX, 0, null, false, true),
            FolderRow(11, "a", "Projekte", FolderRole.CUSTOM, 0, null, false, true),
        )
        show()
        compose.onNodeWithContentDescription("More").performClick()
        text("Move to…").performClick()
        compose.onNodeWithTag("moveSheet").assertIsDisplayed()
        compose.onNodeWithTag("folder11").performClick()
        assertEquals(listOf("move 11"), log)
    }

    @Test @Config(qualifiers = PHONE) fun keys() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.waitForIdle()
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.Delete) }
        assertTrue(log.toString(), log == listOf("next", "previous", "delete"))
    }

    @Test @Config(qualifiers = PHONE) fun moreMenu() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.onNodeWithContentDescription("More").performClick()
        text("Mark as unread").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        text("Move to Spam").performClick()
        compose.onNodeWithContentDescription("Star").performClick()
        compose.onNodeWithContentDescription("Delete").performClick()
        assertEquals(listOf("unread", "spam", "star true", "delete"), log)
    }

    @Test @Config(qualifiers = PHONE) fun trackerLineAndHeldPictures() {
        host.mails.value = mapOf(1L to mail(html = "<p>x</p><img src=\"https://pics.example.test/a.png\">"))
        show()
        compose.onNodeWithText("1 external pictures are not loaded").assertIsDisplayed()
        text("Load external pictures").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("loadImages").assertDoesNotExist()
    }

    private fun replyButtons(all: Boolean) {
        host.mails.value = mapOf(1L to mail().copy(replyAll = all))
        show()
        compose.onNodeWithTag("reply").assertIsDisplayed()
        compose.onNodeWithTag("forward").assertIsDisplayed()
        if (all) compose.onNodeWithTag("replyAll").assertIsDisplayed() else compose.onNodeWithTag("replyAll").assertDoesNotExist()
        text("Reply").assertIsDisplayed()
        compose.onNodeWithContentDescription("Forward").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun replyButtonsPhone() = replyButtons(true)
    @Test @Config(qualifiers = SMALL_TABLET) fun replyButtonsSmallTablet() = replyButtons(true)
    @Test @Config(qualifiers = TABLET) fun replyButtonsTablet() = replyButtons(false)
    @Test @Config(qualifiers = DESKTOP) fun replyButtonsDesktop() = replyButtons(true)
    @Test @Config(qualifiers = "$PHONE-night") fun replyButtonsDark() = replyButtons(true)
    @Test @Config(qualifiers = PHONE) fun replyButtonsBigFont() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show(font = 2f)
        compose.onNodeWithTag("reply").assertIsDisplayed()
        compose.onNodeWithTag("forward").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun replyButtonsAct() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show()
        compose.onNodeWithTag("reply").performClick()
        compose.onNodeWithTag("replyAll").performClick()
        compose.onNodeWithTag("forward").performClick()
        assertEquals(listOf("reply", "replyAll", "forward"), log)
    }

    @Test @Config(qualifiers = PHONE) fun replyMenu() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show()
        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithTag("replyItem").performClick()
        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithTag("replyAllItem").performClick()
        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithTag("forwardItem").performClick()
        assertEquals(listOf("reply", "replyAll", "forward"), log)
    }

    @Test @Config(qualifiers = DESKTOP) fun replyKeys() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show()
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.R); pressKey(Key.A); pressKey(Key.F) }
        assertEquals(listOf("reply", "replyAll", "forward"), log)
    }

    @Test @Config(qualifiers = DESKTOP) fun replyAllKeyNeedsOthers() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.A) }
        assertTrue(log.isEmpty())
    }

    @Test @Config(qualifiers = DESKTOP) fun replyKeysNeedNoModifier() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show()
        compose.onNodeWithTag("subject").performKeyInput {
            keyDown(Key.CtrlLeft); pressKey(Key.R); pressKey(Key.A); pressKey(Key.F); keyUp(Key.CtrlLeft)
            keyDown(Key.AltLeft); pressKey(Key.R); keyUp(Key.AltLeft)
        }
        assertTrue(log.isEmpty())
    }

    @Test @Config(qualifiers = DESKTOP) fun readOnlyOffersNoDeleteOrReply() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show(readOnly = true)
        compose.onNodeWithTag("subject").performKeyInput { pressKey(Key.R); pressKey(Key.A); pressKey(Key.F); pressKey(Key.Delete) }
        assertTrue(log.isEmpty())
        compose.onNodeWithTag("delete").assertDoesNotExist()
        compose.onNodeWithTag("reply").assertDoesNotExist()
        compose.onNodeWithTag("forward").assertDoesNotExist()
        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithTag("replyItem").assertDoesNotExist()
        compose.onNodeWithTag("forwardItem").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun wholeWidthChipOnlyForWideMails() {
        var wide by mutableStateOf(false)
        var whole by mutableStateOf(false)
        compose.setContent { PrudiiTheme { WidthToggle(wide, whole) { whole = !whole; log += "whole $whole" } } }
        compose.onNodeWithTag("wholeWidth").assertDoesNotExist()
        wide = true
        compose.waitForIdle()
        text("Show whole width").assertIsDisplayed()
        compose.onNodeWithTag("wholeWidth").performClick()
        compose.waitForIdle()
        text("Read normally again").assertIsDisplayed()
        compose.onNodeWithTag("wholeWidth").performClick()
        assertEquals(listOf("whole true", "whole false"), log)
        wide = false
        compose.waitForIdle()
        compose.onNodeWithTag("wholeWidth").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun noChipForAMailThatFits() {
        host.mails.value = mapOf(1L to mail())
        show()
        compose.onNodeWithTag("wholeWidth").assertDoesNotExist()
    }

    private val long = (1..80).joinToString("\n\n") { "Absatz $it" }

    private fun scroll(up: Boolean, part: Float = .5f) {
        compose.onNodeWithTag("mailScroll").performTouchInput {
            val far = height * part / 2
            if (up) swipe(center - Offset(0f, far), center + Offset(0f, far), 400) else swipe(center + Offset(0f, far), center - Offset(0f, far), 400)
        }
        compose.waitForIdle()
    }

    private fun box(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    @Test @Config(qualifiers = PHONE) fun the_last_attachment_is_not_under_the_reply_bar() {
        host.mails.value = mapOf(1L to mail(text = long, attachments = listOf(attachment("a.pdf", part = "2"), attachment("zuletzt.pdf", part = "3"))))
        show()
        repeat(20) { scroll(up = false) }
        compose.onNodeWithTag("reply").assertIsDisplayed()
        val last = compose.onNodeWithText("zuletzt.pdf").getBoundsInRoot()
        assertTrue("the end of the mail is free: ${box("replyBar").top} < ${last.bottom}", box("replyBar").top >= last.bottom)
    }

    @Test @Config(qualifiers = PHONE) fun a_missing_picture_has_a_button_to_fetch_again() {
        host.mails.value = mapOf(1L to mail(html = "<p>x</p><img src=\"cid:b@x\" alt=\"b.png\">"))
        host.free = false
        show()
        compose.onNodeWithTag("imagesMissing", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("refetchImages", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, host.refreshCalls)
    }

    @Test @Config(qualifiers = PHONE) fun details_open_on_tap() {
        host.mails.value = mapOf(1L to mail().copy(recipients = "ich@example.test, bob@example.test", toMe = true, moreRecipients = 1))
        show()
        compose.onNodeWithText("to me and 1 more").assertIsDisplayed()
        compose.onNodeWithText("anna@example.test", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("head").performClick()
        text("From: anna@example.test").assertIsDisplayed()
        text("To: ich@example.test, bob@example.test").assertIsDisplayed()
        compose.onNodeWithText("1970", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("head").performClick()
        text("From: anna@example.test").assertDoesNotExist()
    }

    @Test fun time_today_and_day_before() {
        val now = 1_800_000_000_000L // 15 January 2027, 08:00 UTC
        fun at(time: Long, full: Boolean = false) = mailDate(compose.activity, time, ClockMode.H24, full, now, ZoneId.of("UTC"))
        assertEquals("08:00", at(now))
        assertTrue(at(now - 9 * 3_600_000L), at(now - 9 * 3_600_000L).startsWith("Jan 14"))
        assertTrue(at(now, true), listOf("Friday", "January 15", "2027", "08:00").all { it in at(now, true) })
    }

    @Test @Config(qualifiers = PHONE) fun warning_buttons_keep_their_words_in_large_letters() {
        host.mails.value = mapOf(1L to mail(level = ScamLevel.WARNING))
        show(font = 2f)
        assertTrue("${box("scamSpam")}", box("scamSpam").height < 90.dp)
    }

    @Test @Config(qualifiers = PHONE) fun head_names_the_first_recipient() {
        host.mails.value = mapOf(1L to mail().copy(firstRecipient = "Bob"))
        show()
        text("to Bob").assertIsDisplayed()
        host.mails.value = mapOf(1L to mail().copy(firstRecipient = "Bob", moreRecipients = 3))
        text("to Bob and 3 more").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun sender_address_shows_with_a_warning() {
        host.mails.value = mapOf(1L to mail(level = ScamLevel.WARNING))
        show()
        text("anna@example.test").assertIsDisplayed()
        compose.onNodeWithTag("details").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun reply_bar_is_one_row() {
        host.mails.value = mapOf(1L to mail().copy(replyAll = true))
        show()
        val reply = box("reply")
        for (tag in listOf("replyAll", "forward")) {
            assertEquals(reply.top, box(tag).top)
            assertEquals(60f, box(tag).width.value, 1f)
        }
        assertEquals(52f, reply.height.value, 1f)
        assertTrue("${reply.width}", reply.width > 200.dp)
        compose.onNodeWithContentDescription("Reply all").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun reply_bar_hides_and_returns() {
        host.mails.value = mapOf(1L to mail(text = long))
        show()
        compose.onNodeWithTag("reply").assertIsDisplayed()
        scroll(up = false)
        compose.onNodeWithTag("reply").assertIsNotDisplayed()
        scroll(up = true, part = .2f)
        compose.onNodeWithTag("reply").assertIsDisplayed()
        scroll(up = false)
        compose.onNodeWithTag("reply").assertIsNotDisplayed()
        repeat(16) { scroll(up = false) }
        compose.onNodeWithTag("reply").assertIsDisplayed()
        assertTrue("the end of the mail is free", box("replyBar").top >= compose.onNodeWithText("Absatz 80", substring = true).getBoundsInRoot().bottom)
    }

    @Test @Config(qualifiers = PHONE) fun reply_bar_stays_with_talkback() {
        val manager = compose.activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(manager).setTouchExplorationEnabled(true)
        host.mails.value = mapOf(1L to mail(text = long))
        show()
        scroll(up = false)
        compose.onNodeWithTag("reply").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun reply_bar_fades_with_reduced_motion() {
        host.mails.value = mapOf(1L to mail(text = long))
        val model = ReaderViewModel(host, 1, SavedStateHandle(), dispatcher)
        compose.setContent { PrudiiTheme { CompositionLocalProvider(LocalReducedMotion provides true) { ReaderScreen(model, actions()) } } }
        compose.mainClock.autoAdvance = false
        val place = box("replyBar").top
        compose.onNodeWithTag("mailScroll").performTouchInput { swipe(center + Offset(0f, 200f), center - Offset(0f, 200f), 100) }
        compose.mainClock.advanceTimeBy(16)
        assertEquals("it does not move while it fades", place, box("replyBar").top)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("reply").assertIsNotDisplayed()
    }

    @Test @Config(qualifiers = DESKTOP) fun reply_bar_stays_where_there_is_room() {
        host.mails.value = mapOf(1L to mail(text = long))
        show()
        assertEquals(220f, box("reply").width.value, 1f)
        scroll(up = false)
        compose.onNodeWithTag("reply").assertIsDisplayed()
    }

    @Test fun reply_bar_place() {
        val place = ReplyBarPlace(step = 8f, top = 10f, bottom = 60f)
        fun at(y: Int, max: Int = 1000) = place.scrolled(y, max).let { place.away }
        assertFalse(at(9))
        assertTrue(at(40))
        assertTrue("too little to count", at(35))
        assertFalse(at(20))
        assertTrue(at(500))
        assertTrue("the page grew, nobody scrolled", at(500, 2000))
        assertFalse("the end", at(1950, 2000))
    }

    @Test @Config(qualifiers = PHONE) fun title_appears_after_scrolling() {
        host.mails.value = mapOf(1L to mail(text = long))
        show()
        compose.onNodeWithTag("barTitle").assertDoesNotExist()
        val subject = box("subject")
        assertTrue("under the bar of 56 dp: ${subject.top}", subject.top >= 56.dp && subject.top < 60.dp)
        scroll(up = false)
        compose.onNodeWithTag("barTitle").assertIsDisplayed()
        assertTrue(box("barTitle").bottom <= 56.dp)
        repeat(2) { scroll(up = true) }
        compose.onNodeWithTag("barTitle").assertDoesNotExist()
    }

    @Test @Config(qualifiers = DESKTOP) fun text_is_at_most_720_wide() {
        host.mails.value = mapOf(1L to mail())
        show()
        val text = text("Hallo Welt").getBoundsInRoot()
        assertEquals(720f, text.width.value, 1f)
        assertEquals("in the middle", 280f, text.left.value, 1f)
    }

    @Test @Config(qualifiers = PHONE) fun the_edge_is_20() {
        host.mails.value = mapOf(1L to mail())
        show()
        for (left in listOf(text("Hallo Welt").getBoundsInRoot().left, box("subject").left, box("head").left)) assertEquals(20f, left.value, 1f)
    }
}
