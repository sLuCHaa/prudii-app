package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.layout.positionInRoot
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DraftsScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dispatcher = UnconfinedTestDispatcher()
    private val opened = mutableListOf<Long>()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun show(host: FakeOutboxHost, font: Float = 1f) {
        val model = DraftsViewModel(host)
        compose.activityRule.scenario.onActivity {
            it.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                    PrudiiTheme { DraftsScreen(model, {}, { id -> opened += id }) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun has(text: String) = compose.onNodeWithText(text, substring = true).assertIsDisplayed()

    @Test @Config(qualifiers = PHONE) fun drafts() {
        val host = FakeOutboxHost(drafts = listOf(draftRow(1, updatedAt = 10), draftRow(2, updatedAt = 30), draftRow(3, updatedAt = 20)))
        show(host)
        has("Drafts on this device")
        // Newest first.
        val tops = listOf("Entwurf 2", "Entwurf 3", "Entwurf 1").map {
            compose.onNodeWithText(it).fetchSemanticsNode().positionInRoot.y
        }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithText("Entwurf 3").performClick()
        assertEquals(listOf(3L), opened)
        compose.onAllNodesWithContentDescription("Delete draft")[0].performClick()
        has("Delete this draft?")
        assertTrue(host.calls.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(host.calls.isEmpty())
        compose.onAllNodesWithContentDescription("Delete draft")[0].performClick()
        compose.onAllNodesWithText("Delete")[0].performClick()
        assertEquals(listOf("discardDraft:2"), host.calls)
        assertEquals(2, host.draftList.value.size)
    }

    @Test @Config(qualifiers = PHONE) fun hiddenWhenEmpty() {
        val host = FakeOutboxHost(drafts = listOf(draftRow(1)))
        show(host)
        has("Entwurf 1")
        host.draftList.value = emptyList()
        compose.waitForIdle()
        has("No drafts on this device.")
    }

    private fun basics() {
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        has("Drafts on this device")
        has("Entwurf 1")
        compose.onAllNodesWithContentDescription("Delete draft")[0].assertIsDisplayed()
    }

    private fun host() = FakeOutboxHost(drafts = listOf(draftRow(1, updatedAt = 5), draftRow(2, subject = "", updatedAt = 4)))

    @Test @Config(qualifiers = PHONE) fun phone() { show(host()); basics() }
    @Test @Config(qualifiers = SMALL_TABLET) fun smallTablet() { show(host()); basics() }
    @Test @Config(qualifiers = TABLET) fun tablet() { show(host()); basics() }
    @Test @Config(qualifiers = DESKTOP) fun desktop() { show(host()); basics() }
    @Test @Config(qualifiers = "$PHONE-night") fun dark() { show(host()); basics() }
    @Test @Config(qualifiers = PHONE) fun bigFont() { show(host(), font = 2f); basics() }
}
