package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class SettingsHomeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val done = mutableListOf<String>()
    private val actions = HomeActions(
        { done += "open $it" }, { done += "account $it" }, { done += "sign in $it" }, { done += "add" }, { done += "back" },
    )

    /** [accounts]: name to status; the name is the id too. */
    private fun home(
        vararg accounts: Pair<String, SyncStatus>, update: String? = null, selected: HomeChoice? = null, font: Float = 1f,
        allowed: Boolean = true, sidebarChanged: Boolean = false,
    ) = rule.setContent {
        val state = SettingsState(
            accounts.map { (id) -> SettingsAccount(id, id, "$id@example.org", 0xFF336699.toInt(), AccountKind.IMAP, true, false, false, false) },
            allowed, false,
        )
        val sync = accounts.map { (id, status) -> SyncAccount(id, id, 0, SyncMode.entries.first(), status, null, null, false) }
        PrudiiTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                Box(if (selected != null) Modifier.width(348.dp) else Modifier) {
                    SettingsHome(state, sync, Preferences(), null, update, actions, beside = selected != null, selected = selected, sidebarChanged = sidebarChanged)
                }
            }
        }
    }

    private fun lines(text: String): TextLayoutResult {
        val found = mutableListOf<TextLayoutResult>()
        val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(found)
        return found.single()
    }

    @Test
    fun withoutAnAccountThereIsOnlyAdd() {
        home()
        rule.onNodeWithText("Add").performClick()
        assertEquals(listOf("add"), done)
        rule.onAllNodesWithText("The last fetch failed").assertCountEquals(0)
        rule.onNodeWithText("Notifications and fetching").assertIsDisplayed()
    }

    @Test
    fun everyRowOpensItsPage() {
        home("Home" to SyncStatus.ON_TIME, update = "Installed version: 1.0")
        val rows = listOf(
            "Inbox" to SettingsPages.INBOX, "Reading" to SettingsPages.READING, "Writing and signatures" to SettingsPages.WRITING,
            "Appearance" to SettingsPages.APPEARANCE, "Sidebar" to SettingsPages.SIDEBAR, "Notifications and fetching" to SettingsPages.NOTIFICATIONS,
            "Storage and import" to SettingsPages.STORAGE, "Updates" to SettingsPages.UPDATES,
        )
        for ((title, _) in rows) rule.onNodeWithText(title).performScrollTo().performClick()
        rule.onNodeWithText("Home").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(rows.map { "open ${it.second}" } + "account Home" + "back", done)
    }

    @Test
    fun theSidebarRowSaysThatTheOrderIsTheStandardOne() {
        home()
        rule.onNodeWithText("Order of folders and accounts").assertExists()
        rule.onNodeWithText("Your own order").assertDoesNotExist()
    }

    @Test
    fun theSidebarRowSaysThatTheOrderIsYourOwn() {
        home(sidebarChanged = true)
        rule.onNodeWithText("Your own order").assertExists()
    }

    @Test
    fun updatesAreNotOfferedWithoutTheModule() {
        home()
        rule.onNodeWithText("Updates").assertDoesNotExist()
    }

    @Test
    fun onlyProblemsHaveARowAndALoginLeadsToSignIn() {
        home("Home" to SyncStatus.NEEDS_LOGIN, "Work" to SyncStatus.FAILING, "Club" to SyncStatus.WAITING_FOR_WIFI)
        rule.onNodeWithText("Needs a new login").performClick()
        rule.onNodeWithText("The last fetch failed").performClick()
        assertEquals(listOf("sign in Home", "account Work"), done)
        rule.onAllNodesWithText("Home").assertCountEquals(2)
        rule.onAllNodesWithText("Work").assertCountEquals(2)
        rule.onAllNodesWithText("Club").assertCountEquals(1)
    }

    @Test
    fun theRowOfThePageBesideIsSelected() {
        // The import has no row of its own: it belongs to the storage.
        home("Home" to SyncStatus.ON_TIME, selected = HomeChoice.Page(SettingsPages.IMPORT))
        rule.onNodeWithText("Storage and import").assertIsSelected()
        rule.onAllNodes(isSelected()).assertCountEquals(1)
    }

    @Test
    fun theAccountBesideIsSelected() {
        home("Home" to SyncStatus.ON_TIME, "Work" to SyncStatus.ON_TIME, selected = HomeChoice.Account("Work"))
        rule.onNodeWithText("Work").assertIsSelected()
        rule.onAllNodes(isSelected()).assertCountEquals(1)
    }

    @Test
    fun aloneNothingIsSelected() {
        home("Home" to SyncStatus.ON_TIME)
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).assertCountEquals(0)
    }

    @Test
    fun aNameBelowACircleIsNotBrokenInsideAWord() {
        home("Musikschule" to SyncStatus.ON_TIME, "someone@example.org" to SyncStatus.ON_TIME, "Neighbours garden" to SyncStatus.ON_TIME, selected = HomeChoice.Page("inbox"))
        assertEquals(1, lines("Musikschule").lineCount)
        assertEquals(false, lines("Musikschule").isLineEllipsized(0))
        assertEquals("cut at the end", 1, lines("someone@example.org").lineCount)
        assertEquals("between two words", "Neighbours ".length, lines("Neighbours garden").getLineEnd(0))
    }

    @Test
    fun largeFontShowsTheAccountsAsRows() {
        home("Home" to SyncStatus.NEEDS_LOGIN, font = 2f, selected = HomeChoice.Account("Home"))
        rule.onAllNodesWithText("Home")[0].assertIsSelected().performClick()
        rule.onNodeWithText("Add").performClick()
        assertEquals(listOf("account Home", "add"), done)
        assertEquals("in one piece beside its action", false, lines("Needs a new login").let { l ->
            (0 until l.lineCount - 1).any { !"Needs a new login"[l.getLineEnd(it) - 1].isWhitespace() }
        })
    }
}
