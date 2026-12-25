package com.prudii.mail

import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.proto.POP3
import com.prudii.mail.proto.ProtoTestBase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config

/** The overview of the settings with a page beside it, in the real app. */
@Config(qualifiers = "w1280dp-h480dp")
class SettingsPanesTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun settings(test: (ActivityScenario<MainActivity>, MainViewModel) -> Unit) {
        addAccount("a")
        addAccount("b", POP3)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            lateinit var screens: MainViewModel
            scenario.onActivity {
                screens = ViewModelProvider(it)[MainViewModel::class.java]
                screens.openSettings()
            }
            compose.waitForIdle()
            test(scenario, screens)
        }
    }

    private fun left(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(OVERVIEW_PANE)))
    private fun right(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(PAGE_PANE)))

    private fun ActivityScenario<MainActivity>.secure(): Boolean {
        var flags = 0
        onActivity { flags = it.window.attributes.flags }
        return flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    /** Where the page that comes stands in each frame after [change], until it rests. */
    private fun way(change: () -> Unit): Set<Float> {
        compose.mainClock.autoAdvance = false
        change()
        val seen = mutableSetOf<Float>()
        repeat(12) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithTag(PAGE_PANE).fetchSemanticsNodes().singleOrNull()?.let { seen += it.positionInRoot.x }
        }
        val leaving = compose.onAllNodesWithTag(LEAVING_PAGE).fetchSemanticsNodes().size
        // A movement that is not finished keeps later lists in this process from loading.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        if (seen.size == 1) assertEquals("the cross-fade is over", 0, leaving)
        return seen
    }

    @Test
    fun theOverviewStaysWhereItWasScrolled() = settings { _, _ ->
        left("Storage and import").performScrollTo()
        fun place(): Rect = left("Storage and import").fetchSemanticsNode().boundsInRoot
        val before = place()
        left("Storage and import").performClick()
        compose.waitForIdle()
        left("Storage and import").assertIsSelected()
        assertEquals(before, place())
        right("Take over from PC").performScrollTo().performClick()
        compose.waitForIdle()
        right("Choose backup file").assertIsDisplayed()
        assertEquals("one page deeper", before, place())
        left("Storage and import").assertIsSelected()
    }

    @Test
    fun aPageSlidesIn() = settings { _, _ ->
        assertNotEquals(1, way { left("Reading").performClick() }.size)
    }

    @Test
    fun withReducedMotionAPageOnlyFades() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        settings { _, _ ->
            assertEquals(1, way { left("Reading").performClick() }.size)
            left("Reading").assertIsSelected()
        }
    }

    @Test
    fun aPageWithAPasswordIsSecretOnlyWhileItIsThere() = settings { scenario, screens ->
        assertEquals(false, scenario.secure())
        scenario.onActivity { screens.openFromHome(Screen.Accounts("a", AccountEntry.SIGN_IN)) }
        compose.waitForIdle()
        assertTrue("the overview beside it changes nothing", scenario.secure())
        left("Inbox").performClick()
        compose.waitForIdle()
        assertEquals(false, scenario.secure())
        left("Inbox").assertIsSelected()
    }

    @Test
    fun deletingTheOpenAccountLeavesTheOverview() = settings { _, screens ->
        compose.runOnUiThread { screens.openFromHome(Screen.Accounts("b", AccountEntry.ACCOUNT)) }
        compose.waitForIdle()
        left("bert").assertIsSelected()
        runBlocking { sync.delete("b") }
        compose.waitForIdle()
        left("bert").assertDoesNotExist()
        left("anna").assertIsDisplayed()
        left("Inbox").assertIsSelected()
        assertEquals(listOf(Screen.Settings(null)), screens.navigation.stack.value.filter { it is Screen.Settings || it is Screen.Accounts })
    }
}
