package com.prudii.mail

import android.os.Looper
import android.view.Choreographer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.proto.POP3
import com.prudii.mail.proto.ProtoTestBase
import kotlin.coroutines.ContinuationInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The settings pages answer at once and move cleanly: what is there in the first frame, where the overview stands after a page,
 * and what happens when the user changes their mind in the middle of the movement.
 */
@Config(qualifiers = "w400dp-h400dp-xhdpi")
class SettingsMoveTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    /** See [ScreenMotionTest]: Compose's dispatcher for the main thread outlives a test. */
    @Before
    fun wakeTheDispatcher() {
        val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor]!!
        val run = dispatcher.javaClass.getDeclaredField("dispatchCallback").apply { isAccessible = true }.get(dispatcher)
        (run as Choreographer.FrameCallback).doFrame(System.nanoTime())
    }

    private fun app(test: (ActivityScenario<MainActivity>, MainViewModel) -> Unit) {
        addAccount("a")
        addAccount("b", POP3)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            lateinit var screens: MainViewModel
            scenario.onActivity { screens = ViewModelProvider(it)[MainViewModel::class.java] }
            test(scenario, screens)
        }
    }

    private fun ActivityScenario<MainActivity>.back() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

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

    private fun bounds(tag: String): Rect? =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
            ?.let { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }

    private fun onPage(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(SCREEN)))

    // --- There from the first frame -----------------------------------------------------------------------------------------

    @Test
    fun theOverviewHasItsAccountsInTheFirstFrame() = app { _, screens ->
        freeze()
        screens.openSettings(null)
        frames(1)
        onPage("anna").assertExists()
        onPage("bert").assertExists()
        onPage("Reading").assertExists()
        settle()
    }

    @Test
    fun theAccountPageHasItsContentInTheFirstFrame() = app { scenario, screens ->
        scenario.onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        freeze()
        onPage("anna").performClick()
        frames(1)
        // The state of the fetch and the name are not a wait for the flows: the first frame has them.
        onPage("Fetch now").assertExists()
        onPage("Name and colour").assertExists()
        settle()
    }

    @Test
    fun thisDeviceIsInTheFirstFrameOfItsPage() = app { scenario, screens ->
        scenario.onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        freeze()
        scenario.onActivity { screens.openFromHome(Screen.Settings("notifications")) }
        frames(1)
        onPage("This device").assertExists()
        settle()
    }

    // --- Where the overview stands ------------------------------------------------------------------------------------------

    @Test
    fun theOverviewKeepsItsPlaceAfterAPageAndStartsAtTheTopAfterReopening() = app { scenario, screens ->
        scenario.onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        val first = compose.onNode(hasText("anna") and hasAnyAncestor(hasTestTag(SCREEN))).fetchSemanticsNode().boundsInRoot
        onPage("Storage and import").performScrollTo()
        compose.waitForIdle()
        val scrolled = onPage("Storage and import").fetchSemanticsNode().boundsInRoot
        onPage("Storage and import").performClick()
        compose.waitForIdle()
        scenario.back()
        compose.waitForIdle()
        assertEquals("after the page the overview is where it was", scrolled, onPage("Storage and import").fetchSemanticsNode().boundsInRoot)
        // Closing the settings forgets the place.
        scenario.back()
        compose.waitForIdle()
        scenario.onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        assertEquals(first, compose.onNode(hasText("anna") and hasAnyAncestor(hasTestTag(SCREEN))).fetchSemanticsNode().boundsInRoot)
    }

    // --- A change of mind in the middle of the movement ---------------------------------------------------------------------

    /** Where the page that is on its way in stands in each frame. */
    private fun ActivityScenario<MainActivity>.shuttle(screens: MainViewModel): List<Float> {
        onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        freeze()
        val seen = mutableListOf<Float>()
        fun watch(count: Int) = frames(count) { bounds(SCREEN)?.let { seen += it.left } }
        onActivity { screens.openFromHome(Screen.Settings("reading")) }
        watch(4)
        back()
        watch(3)
        onActivity { screens.openFromHome(Screen.Settings("reading")) }
        watch(2)
        back()
        watch(2)
        onActivity { screens.openFromHome(Screen.Settings("storage")) }
        watch(40)
        return seen
    }

    @Test
    fun aQuickBackAndForthOnAPhoneEndsOnTheLastPageWithoutAJump() = app { scenario, screens ->
        val seen = scenario.shuttle(screens)
        settle()
        assertEquals(Screen.Settings("storage"), screens.navigation.stack.value.last())
        assertEquals(0f, bounds(SCREEN)!!.left, 0.5f)
        assertEquals("nothing is left of the page that went", 0, compose.onAllNodesWithTag(LEAVING).fetchSemanticsNodes().size)
        // The page never stands further out than where it starts, and the way to rest does not turn back on itself by a jump.
        val width = compose.onAllNodesWithTag(SCREEN).fetchSemanticsNodes().single().size.width.toFloat()
        assertTrue("$seen", seen.all { it in -width..width })
        val last = seen.takeLast(25)
        assertTrue("the last pages come to rest: $last", last.zipWithNext().all { (a, b) -> b <= a + 0.5f || a <= 0.5f })
        onPage("Storage and import").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h480dp-xhdpi")
    fun aQuickBackAndForthWithAPageBesideTheOverviewEndsOnTheLastPage() = app { scenario, screens ->
        scenario.onActivity { screens.openSettings(null) }
        compose.waitForIdle()
        freeze()
        val seen = mutableListOf<Float>()
        fun watch(count: Int) = frames(count) { bounds(PAGE_PANE)?.let { seen += it.left } }
        fun click(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(OVERVIEW_PANE))).performClick()
        click("Reading")
        watch(4)
        click("Inbox")
        watch(3)
        click("Reading")
        watch(40)
        settle()
        assertEquals(Screen.Settings("reading"), screens.navigation.stack.value.last())
        assertEquals("nothing is left of the pages that went", 0, compose.onAllNodesWithTag(LEAVING_PAGE).fetchSemanticsNodes().size)
        val rest = seen.last()
        assertTrue("the page comes to rest: ${seen.takeLast(25)}", seen.takeLast(25).all { it <= rest + 0.5f } && seen.takeLast(10).all { it == rest })
        // A page that comes in starts 48 dp from its place, on either side; none stands further out.
        val travel = 48 * 2f + 1f
        assertTrue("never further out than the way: $seen", seen.all { kotlin.math.abs(it - rest) <= travel })
        compose.onNode(hasText("Reading") and hasAnyAncestor(hasTestTag(OVERVIEW_PANE))).assertExists()
    }
}
