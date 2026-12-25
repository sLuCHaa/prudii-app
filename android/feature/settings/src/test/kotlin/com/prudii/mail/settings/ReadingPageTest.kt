package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import com.prudii.mail.data.AccountKind
import com.prudii.mail.ui.MailTextSize
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun account(images: Boolean = false) =
    SettingsAccount("a", "Privat", "a@example.org", 0xFF336699.toInt(), AccountKind.IMAP, true, false, images, false)

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class ReadingPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var size: MailTextSize? = null
    private val images = mutableListOf<Pair<String, Boolean>>()
    private var strip: Boolean? = null

    private fun show(prefs: Preferences = Preferences(), accounts: List<SettingsAccount> = listOf(account())) {
        rule.setContent {
            PrudiiTheme { ReadingPage(prefs, accounts, {}, { id, on -> images += id to on }, { strip = it }, { size = it }) }
        }
    }

    private val slider get() = rule.onNode(hasContentDescription("Text size of mails"))

    @Test
    fun theSliderTellsItsValueAndSetsIt() {
        show()
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100 %"))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        assertEquals(MailTextSize.P150, size)
    }

    @Test
    fun theSliderReportsItsSteps() {
        show(Preferences(mailTextSize = MailTextSize.P130))
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "130 %"))
        val range = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(2f, range.current, 0f)
        assertEquals(0f..3f, range.range)
        assertEquals(2, range.steps)
    }

    @Test
    fun aTouchAnywhereChoosesTheNearestStep() {
        show()
        slider.performTouchInput { click(Offset(width * 0.99f, centerY)) }
        assertEquals(MailTextSize.P150, size)
        slider.performTouchInput { click(Offset(width * 0.4f, centerY)) }
        assertEquals(MailTextSize.P115, size)
    }

    @Test
    fun theSliderIsAtLeast48dpHigh() {
        show()
        slider.assertIsDisplayed()
        val height = slider.fetchSemanticsNode().size.height
        // Robolectric draws at 1 px per dp here at the least; the touch area is 48 dp.
        assertTrue(height.toString(), height >= 48)
    }

    @Test
    fun theStepsLieEvenlyAndRightToLeftTurnsThemRound() {
        assertEquals(0.125f, stepCentre(0, 4), 0.0001f)
        assertEquals(0.875f, stepCentre(3, 4), 0.0001f)
        assertEquals(0, stepAt(0f, 400f, 4, rtl = false))
        assertEquals(3, stepAt(400f, 400f, 4, rtl = false))
        assertEquals(1, stepAt(150f, 400f, 4, rtl = false))
        assertEquals(3, stepAt(0f, 400f, 4, rtl = true))
        assertEquals(0, stepAt(400f, 400f, 4, rtl = true))
        assertEquals(0, stepAt(10f, 0f, 4, rtl = false))
    }

    @Test
    fun theSampleTextIsSilentAndTheTrackerNoteHasNoSwitch() {
        show()
        rule.onNodeWithText("Hello Anna,").assertDoesNotExist()
        rule.onNodeWithText("Trackers in mails are always blocked. There is no switch for it.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun linksAndPicturesAreSwitchedPerChoice() {
        show()
        rule.onNodeWithText("Cut tracking from links").performScrollTo().performClick()
        assertEquals(false, strip)
        rule.onNodeWithText("Privat").performScrollTo().performClick()
        assertEquals(listOf("a" to true), images)
    }

    @Test
    fun withoutAnAccountThereAreNoPictureRows() {
        show(accounts = emptyList())
        rule.onNodeWithText("Pictures from the internet").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Privat").assertDoesNotExist()
    }
}
