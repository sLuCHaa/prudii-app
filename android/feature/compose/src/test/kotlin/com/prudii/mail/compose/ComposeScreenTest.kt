package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal const val PHONE = "w400dp-h800dp-port"
internal const val SMALL_TABLET = "w700dp-h900dp-port"
internal const val TABLET = "w1000dp-h800dp-land"
internal const val DESKTOP = "w1280dp-h800dp-land"

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class ComposeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val host = FakeComposeHost()
    private val dispatcher = UnconfinedTestDispatcher()
    private val closed = mutableListOf<ComposeClosed>()
    private lateinit var model: ComposeViewModel
    private var font = 1f

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun draw() {
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                    PrudiiTheme { ComposeScreen(shown, { reason -> closed += reason }) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun show(fontScale: Float = 1f) {
        font = fontScale
        model = ComposeViewModel(host, 1, SavedStateHandle(), saveDelayMillis = 500)
        draw()
    }

    private fun basics() {
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.onNodeWithContentDescription("Attach file").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        compose.onNodeWithContentDescription("More").assertIsDisplayed()
        compose.onNodeWithText("New message").assertIsDisplayed()
        compose.onNodeWithText("ich@example.test").assertIsDisplayed()
        compose.onNodeWithTag("field-TO").assertIsDisplayed()
        compose.onNodeWithTag("field-SUBJECT").assertIsDisplayed()
        compose.onNodeWithTag("field-BODY").assertIsDisplayed()
        compose.onNodeWithText("Cc Bcc").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun phone() { show(); basics() }
    @Test @Config(qualifiers = SMALL_TABLET) fun smallTablet() { show(); basics() }
    @Test @Config(qualifiers = TABLET) fun tablet() { show(); basics() }
    @Test @Config(qualifiers = DESKTOP) fun desktop() { show(); basics() }
    @Test @Config(qualifiers = "$PHONE-night") fun dark() { show(); basics() }
    @Test @Config(qualifiers = PHONE) fun bigFont() { show(fontScale = 2f); basics() }

    @Test @Config(qualifiers = DESKTOP) fun textIsNotWiderThan840() {
        show()
        val width = compose.onNodeWithTag("field-BODY").getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue("$width", width <= 840.dp)
    }

    @Test @Config(qualifiers = PHONE) fun sendStaysOffUntilTask14() {
        show()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Attach file").assertIsEnabled()
    }

    @Test @Config(qualifiers = PHONE) fun typingReachesTheDraft() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("Hallo")
        compose.mainClock.advanceTimeBy(700)
        model.onStop()
        compose.waitForIdle()
        assertEquals("Hallo", host.stored.value!!.draft.subject)
    }

    @Test @Config(qualifiers = PHONE) fun rotation() {
        show()
        compose.onNodeWithTag("field-BODY").performTextInput("Hallo Welt")
        compose.onNodeWithTag("field-BODY").performTextInputSelection(TextRange(3))
        compose.waitForIdle()
        RuntimeEnvironment.setQualifiers("+w800dp-h400dp-land")
        compose.activityRule.scenario.recreate()
        draw()
        compose.onNodeWithTag("field-BODY").assertIsFocused()
        val ui = model.ui.value as ComposeUi.Editing
        assertEquals("Hallo Welt", ui.form.body.text)
        assertEquals(TextRange(3), ui.form.body.selection)
        assertEquals(ComposeField.BODY, ui.focus)
        compose.onNodeWithTag("field-BODY").assertTextContainsInput("Hallo Welt")
        // The turn stopped the screen: what was typed is stored, in the same draft.
        assertEquals("Hallo Welt", host.stored.value!!.draft.text)
        assertTrue(host.saves.all { it.id == 1L })
    }

    @Test @Config(qualifiers = PHONE) fun discardAsksFirst() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("x")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Discard draft").performClick()
        compose.onNodeWithText("Discard this draft?").assertIsDisplayed()
        assertEquals(0, host.discarded)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, host.discarded)
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Discard draft").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.waitForIdle()
        assertEquals(1, host.discarded)
        assertEquals(listOf(ComposeClosed.DISCARDED), closed)
    }

    @Test @Config(qualifiers = PHONE) fun closeButtonKeepsContent() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("Betreff")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertEquals(listOf(ComposeClosed.KEPT), closed)
        assertEquals("Betreff", host.stored.value!!.draft.subject)
    }

    @Test @Config(qualifiers = PHONE) fun senderCanBePicked() {
        show()
        compose.onNodeWithText("ich@example.test").performClick()
        compose.onNodeWithText("Arbeit").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("arbeit@example.test").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun fromRowSaysWhichAccountIsChosen() {
        show()
        val node = compose.onNode(androidx.compose.ui.test.hasStateDescription("ich@example.test")).fetchSemanticsNode()
        assertEquals("ich@example.test", node.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription])
    }

    @Test @Config(qualifiers = PHONE) fun saveFailureIsTold() {
        show()
        host.failSaves = 1
        compose.onNodeWithTag("field-BODY").performTextInput("Wichtig")
        model.onStop()
        compose.waitForIdle()
        compose.onNodeWithText("The draft could not be saved").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextContainsInput(text: String) =
        assertTrue(fetchSemanticsNode().config.toString().contains(text))
}
