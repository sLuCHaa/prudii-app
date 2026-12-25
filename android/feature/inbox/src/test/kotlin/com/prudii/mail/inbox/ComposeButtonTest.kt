package com.prudii.mail.inbox

import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.material3.adaptive.HingeInfo
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** A new mail can be started from the button over the list, from the rail and with Ctrl+N. */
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

    @Test fun label_shows_at_top_and_hides_on_scroll() {
        longList(PHONE)
        assertLabel(true)
        val right = fab().getUnclippedBoundsInRoot().right
        assertEquals(400.dp - 16.dp, right)
        scrollTo(20)
        assertLabel(false)
        assertEquals("the right edge stays", right, fab().getUnclippedBoundsInRoot().right)
        scrollTo(0)
        assertLabel(true)
    }

    @Test fun talkback_reads_the_word_in_both_forms() {
        longList(PHONE)
        assertReadOnce()
        scrollTo(20)
        assertReadOnce()
    }

    @Test fun label_change_is_instant_with_reduced_motion() {
        fun widthSoonAfterScroll(): Float {
            compose.mainClock.autoAdvance = false
            list().performScrollToIndex(20)
            // One frame for the scroll, one for the news of it, one for the button.
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            val width = fab().getUnclippedBoundsInRoot().run { right - left }.value
            // Work left waiting for a frame would block the main dispatcher for the tests after this one.
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            return width
        }
        longList(PHONE)
        assertTrue("moves over time", widthSoonAfterScroll() > 57f)
        scrollTo(0)
        Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        showWithCompose()
        waitForMails()
        assertLabel(true)
        assertEquals(56f, widthSoonAfterScroll(), 0.5f)
    }

    @Test fun anotherFolderOrFilterStartsWithTheLabel() {
        longList(PHONE)
        scrollTo(20)
        model.open(MailScope.AllOf(FolderRole.TRASH))
        compose.waitForIdle()
        assertLabel(true)
        model.openInbox()
        waitForMails()
        assertLabel(false)
        text("Ungelesen").tap()
        assertLabel(true)
    }

    @Test fun backFromAMailToAScrolledListOnlyTheIconShows() {
        longList(PHONE)
        scrollTo(20)
        mail("Betreff 20.").tap()
        assertEquals(0, compose.onAllNodesWithTagCount("compose-fab"))
        back()
        waitForMails()
        assertLabel(false)
    }

    @Test fun inRightToLeftTheIconComesFirstFromTheRight() {
        longList("ar-ldrtl-w400dp-h800dp-port")
        val button = fab().getUnclippedBoundsInRoot()
        val word = compose.onNodeWithTag("compose-label", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("the button lies on the other side", 16.dp, button.left)
        // Margin 16, icon 24 and gap 10 on the right, only the margin on the left.
        assertEquals(button.right - 50.dp, word.right)
        assertEquals(button.left + 16.dp, word.left)
    }

    @Test fun nextToAMailTheButtonStaysInTheListPane() {
        longList(UPRIGHT)
        for (index in listOf(0, 20)) {
            scrollTo(index)
            assertLabel(index == 0)
            assertEquals(336.dp - 16.dp, fab().getUnclippedBoundsInRoot().right)
        }
    }

    @Test fun onAFoldTheButtonFollowsTheWiderListPane() {
        posture = Posture(hingeList = listOf(HingeInfo(Rect(400f, 0f, 440f, 900f), false, true, true, true)))
        longList("de-w840dp-h900dp-port")
        assertEquals(400.dp - 16.dp, fab().getUnclippedBoundsInRoot().right)
    }

    @Test fun theLastMailCanBeScrolledClearOfTheButton() {
        longList(PHONE)
        list().performScrollToNode(hasContentDescription("Betreff 39.", substring = true))
        scrollTo(40)
        val last = mail("Betreff 39.").getUnclippedBoundsInRoot()
        val top = fab().getUnclippedBoundsInRoot().top
        assertTrue("${last.bottom} is above $top", last.bottom <= top)
    }

    private fun longList(size: String) {
        RuntimeEnvironment.setQualifiers("+$size")
        seed {
            account("a", "Privat")
            folder("a", role = FolderRole.TRASH, path = "Trash", onServer = 0)
            val inbox = folder("a", onServer = 40)
            repeat(40) { mail(inbox, "Betreff $it.", NOW - it * 60_000L) }
        }
        showWithCompose()
        waitForMails()
    }

    /** The pages come from another thread. */
    private fun waitForMails() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Betreff", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun fab() = compose.onNodeWithTag("compose-fab")

    private fun scrollTo(index: Int) {
        list().performScrollToIndex(index)
        compose.waitForIdle()
    }

    private fun assertLabel(shown: Boolean) {
        val labels = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("compose-label"), useUnmergedTree = true)
        assertEquals(if (shown) 1 else 0, labels.fetchSemanticsNodes().size)
        fab().assertHeightIsEqualTo(56.dp)
        // Letters are one pixel wide without real fonts: icon and margins 66 dp, the rest is the word.
        if (shown) fab().assertWidthIsAtLeast(70.dp) else fab().assertWidthIsEqualTo(56.dp)
    }

    private fun assertReadOnce() {
        val button = fab().fetchSemanticsNode().config
        assertEquals(listOf("Verfassen"), button.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(null, button.getOrNull(SemanticsProperties.Text))
        assertEquals(Role.Button, button.getOrNull(SemanticsProperties.Role))
        val speaking = SemanticsMatcher("says the word") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Verfassen") ||
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Verfassen" }
        }
        assertEquals(1, compose.onAllNodes(speaking, useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
