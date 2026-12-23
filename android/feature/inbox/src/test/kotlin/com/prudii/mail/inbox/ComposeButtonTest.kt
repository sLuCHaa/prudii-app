package com.prudii.mail.inbox

import androidx.activity.compose.setContent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.MailRepository
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** A new mail can be started from the round button, from the rail and with Ctrl+N. */
@OptIn(ExperimentalTestApi::class)
class ComposeButtonTest : LayoutTest() {
    private val asked = mutableListOf<String?>()

    private fun showWithCompose() {
        model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        val (shown, folded) = model to posture
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { MailLayout(shown, folded, onCompose = { id -> asked += id }) } }
        }
        compose.waitForIdle()
    }

    @Test fun theRoundButtonOnAPhone() {
        RuntimeEnvironment.setQualifiers("+$PHONE")
        showWithCompose()
        compose.onNodeWithTag("compose-fab").performClick()
        assertEquals(listOf<String?>(null), asked)
    }

    @Test fun theButtonInTheRail() {
        RuntimeEnvironment.setQualifiers("+$ACROSS")
        showWithCompose()
        compose.onNodeWithTag("compose-rail").performClick()
        assertEquals(listOf<String?>(null), asked)
        compose.onAllNodesWithTagCount("compose-fab").let { assertEquals(0, it) }
    }

    @Test fun ctrlN() {
        RuntimeEnvironment.setQualifiers("+$PHONE")
        showWithCompose()
        // A keyboard user has the focus somewhere; the key travels down from the window to it.
        compose.onNodeWithTag("compose-fab").requestFocus()
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.N)
            keyUp(Key.CtrlLeft)
        }
        assertEquals(listOf<String?>(null), asked)
    }

    @Test fun withoutTheCallbackThereIsNoButton() {
        RuntimeEnvironment.setQualifiers("+$PHONE")
        show()
        assertEquals(0, compose.onAllNodesWithTagCount("compose-fab"))
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
