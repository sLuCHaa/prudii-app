package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.MailRepository
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class SearchScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()
    private val recent = MutableStateFlow(listOf("alte Suche"))
    private val history = object : SearchHistory {
        override val recent = this@SearchScreenTest.recent
        override fun add(query: String) { recent.value = listOf(query) + recent.value }
        override fun remove(query: String) { recent.value -= query }
        override fun clear() { recent.value = emptyList() }
    }

    @After fun tearDown() = db.close()

    private fun show(qualifiers: String): SearchViewModel {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        runBlocking {
            box.account("a")
            val inbox = box.folder("a")
            box.mail(inbox, "Hallenzeiten", text = "Dienstags um 19 Uhr")
            box.mail(inbox, "Messe 2027", from = "Anna Berg", text = "Stand 12")
        }
        val inboxModel = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        val search = SearchViewModel(MailRepository(db), history, SavedStateHandle(), { NOW })
        compose.activityRule.scenario.onActivity { it.setContent { PrudiiTheme { MailLayout(inboxModel, Posture(), search = search) } } }
        compose.waitForIdle()
        return search
    }

    private fun type(text: String) {
        compose.onNodeWithTag(SEARCH_FIELD).performTextInput(text)
        rest()
    }

    /** The input rests; the search of the database takes its own time. */
    private fun rest() {
        org.robolectric.shadows.ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        Thread.sleep(300)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.waitForIdle()
    }

    @Test fun screens() {
        val search = show("de-w400dp-h800dp-port")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Letzte Suchen").assertIsDisplayed()
        compose.onNodeWithText("alte Suche").assertIsDisplayed()
        compose.onNodeWithText("Durchsucht werden die Mails auf diesem Gerät.").assertIsDisplayed()
        type("hall")
        compose.onNode(hasContentDescription("Hallenzeiten", substring = true) and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithText("Durchsucht werden die Mails auf diesem Gerät.").assertIsDisplayed()
        compose.onNodeWithTag(SEARCH_FIELD).performTextInput("xyz")
        rest()
        compose.onNodeWithText("Keine Mails gefunden").assertIsDisplayed()
        compose.onNodeWithText("Ungelesen").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Mit diesen Filtern keine Mails gefunden").assertIsDisplayed()
        compose.onNodeWithText("Filter entfernen").performClick()
        compose.waitForIdle()
        assertTrue(!search.filtered.value)
    }

    @Test fun theTermStaysWhileReading() {
        show("de-w1280dp-h800dp-land")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.waitForIdle()
        type("messe")
        val hit = compose.onNode(hasContentDescription("Messe 2027", substring = true) and hasClickAction())
        hit.performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Stand 12").assertIsDisplayed()
        compose.onNodeWithTag(SEARCH_FIELD).assertIsDisplayed()
        assertEquals("messe", compose.onNodeWithTag(SEARCH_FIELD).fetchSemanticsNode().config.let { c ->
            c[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        })
        assertTrue(hit.getUnclippedBoundsInRoot().right <= compose.onNodeWithText("Stand 12").getUnclippedBoundsInRoot().left)
    }
}
