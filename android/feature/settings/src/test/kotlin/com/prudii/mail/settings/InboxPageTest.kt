package com.prudii.mail.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class InboxPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val swiped = mutableListOf<Pair<Boolean, SwipeAction>>()
    private var sort: MailSort? = null
    private val switches = mutableMapOf<String, Boolean>()

    private fun show(prefs: Preferences = Preferences()) {
        rule.setContent {
            PrudiiTheme {
                InboxPage(
                    prefs, {}, { right, action -> swiped += right to action }, { switches["hide"] = it },
                    { switches["all"] = it }, { switches["cleanup"] = it }, { switches["starred"] = it }, { sort = it },
                )
            }
        }
    }

    private fun inSheet(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun everySettingIsThereWithItsValue() {
        show()
        rule.onNodeWithText("Swipe right").assertIsDisplayed()
        rule.onNodeWithText("Swipe left").assertIsDisplayed()
        // The rows show what is chosen: archive to the right, delete to the left.
        rule.onNodeWithText("Archive").assertIsDisplayed()
        rule.onNodeWithText("Delete").assertIsDisplayed()
        rule.onNodeWithText("Newest first").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Hide starred mails in the inbox").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Unread count in every folder").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Count in Spam and Trash").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Count in Starred").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSwitchesTurnTheOtherWayRound() {
        show()
        rule.onNodeWithText("Hide starred mails in the inbox").performScrollTo().performClick()
        rule.onNodeWithText("Unread count in every folder").performScrollTo().performClick()
        rule.onNodeWithText("Count in Spam and Trash").performScrollTo().performClick()
        rule.onNodeWithText("Count in Starred").performScrollTo().performClick()
        // Today: hide starred off, all folders off, spam and trash on, starred off.
        assertEquals(mapOf("hide" to true, "all" to true, "cleanup" to false, "starred" to true), switches)
    }

    @Test
    fun eachSideHasItsOwnChoice() {
        show()
        rule.onNodeWithText("Swipe right").performClick()
        inSheet("Mark as read").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Swipe left").performClick()
        inSheet("Nothing").performClick()
        rule.waitForIdle()
        assertEquals(listOf(true to SwipeAction.MARK_READ, false to SwipeAction.NOTHING), swiped)
    }

    @Test
    fun theOrderOfTheListsIsChosen() {
        show()
        rule.onNodeWithText("Newest first").performScrollTo().performClick()
        inSheet("Sender, A to Z").performClick()
        rule.waitForIdle()
        assertEquals(MailSort.SENDER_ASC, sort)
    }

    @Test
    fun theSampleIsOnlyAPictureForScreenReaders() {
        show()
        rule.onNode(hasContentDescription("Swipe demonstration")).assertIsDisplayed()
        // The made-up mail is silent.
        rule.onNodeWithText("Anna Example").assertDoesNotExist()
        rule.onNodeWithText("Swipe the row in either direction to try it.").assertIsDisplayed()
    }

    @Test
    fun swipingTheSampleChangesNothing() {
        show()
        val demo = rule.onNode(hasContentDescription("Swipe demonstration"))
        demo.performTouchInput { swipeRight() }
        rule.waitForIdle()
        demo.performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertTrue(swiped.isEmpty())
        assertTrue(switches.isEmpty())
        assertEquals(null, sort)
    }

    @Test
    fun aSideSetToNothingStillStandsStill() {
        show(Preferences(swipeRight = SwipeAction.NOTHING, swipeLeft = SwipeAction.NOTHING))
        rule.onNode(hasContentDescription("Swipe demonstration")).performTouchInput { swipeRight() }
        rule.waitForIdle()
        rule.onNode(hasContentDescription("Swipe demonstration")).assertIsDisplayed()
    }

    @Test
    fun theActionGoesOffFromThirtyPercent() {
        assertFalse(triggers(29f, 100f))
        assertTrue(triggers(30f, 100f))
        assertTrue(triggers(-31f, 100f))
        assertFalse(triggers(-10f, 100f))
        assertFalse(triggers(50f, 0f))
    }

    @Test
    fun everyActionHasATextAndAnIcon() {
        for (action in SwipeAction.entries) {
            assertTrue(swipeName(action) != 0)
            assertTrue(swipeIcon(action) != 0)
        }
        assertEquals(4, SwipeAction.entries.map(::swipeIcon).toSet().size)
    }

    @Test
    fun theSampleTimeFollowsTheClock() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hours24 = sampleTime(context, ClockMode.H24)
        val hours12 = sampleTime(context, ClockMode.H12)
        assertTrue(hours24, hours24.startsWith("18:30"))
        assertTrue(hours12, hours12.contains("6:30"))
    }
}
