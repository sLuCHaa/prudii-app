package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class SidebarPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val done = mutableListOf<String>()
    private var ui by mutableStateOf(SidebarUi())

    private fun account(id: String, vararg folders: String) =
        SidebarAccount(id, id, 0xFF336699.toInt(), folders.map { SidebarFolder("INBOX/$it", it) })

    private fun show(start: SidebarUi) {
        ui = start
        rule.setContent {
            PrudiiTheme {
                SidebarPage(
                    ui, { done += "back" }, { done += "folders ${it.joinToString()}" }, { done += "accounts ${it.joinToString()}" },
                    { id, paths -> done += "own $id ${paths.joinToString()}" }, { done += "reset" },
                )
            }
        }
    }

    /** As a screen reader does it at the handle of [name]. */
    private fun move(name: String, action: String) {
        val node = rule.onNodeWithContentDescription("Move $name").performScrollTo().fetchSemanticsNode()
        rule.runOnIdle { node.config[SemanticsActions.CustomActions].single { it.label == action }.action() }
        rule.waitForIdle()
    }

    @Test
    fun aloneThereAreOnlyTheFolders() {
        show(SidebarUi(accounts = listOf(account("Home", "Club"))))
        rule.onNodeWithText("Sent").assertExists()
        rule.onAllNodesWithText("Only with accounts that have it").assertCountEquals(2)
        rule.onNodeWithText("Accounts").assertDoesNotExist()
        rule.onNodeWithText("Own folders: Home").assertDoesNotExist()
        rule.onNodeWithText("Reset").assertDoesNotExist()
    }

    @Test
    fun cardsAppearFromTwo() {
        show(SidebarUi(accounts = listOf(account("Home", "Club", "Bills"), account("Work", "Team"))))
        rule.onNodeWithText("Accounts").assertExists()
        rule.onNodeWithText("Own folders: Home").assertExists()
        rule.onNodeWithText("Own folders: Work").assertDoesNotExist()
        rule.onNodeWithContentDescription("Move Bills").assertExists()
        rule.onNodeWithContentDescription("Move Team").assertDoesNotExist()
    }

    @Test
    fun aScreenReaderReportsTheNewOrderOfTheFolders() {
        show(SidebarUi())
        move("Drafts", "Move up")
        val order = listOf(FolderRole.DRAFTS, FolderRole.SENT) + DEFAULT_FOLDER_ORDER.drop(2)
        assertEquals(listOf("folders ${order.joinToString()}"), done)
    }

    @Test
    fun theAccountsAndOwnFoldersReportIdsAndPaths() {
        show(SidebarUi(accounts = listOf(account("Home", "Club", "Bills"), account("Work"))))
        move("Home", "Move down")
        move("Bills", "Move up")
        assertEquals(listOf("accounts Work, Home", "own Home INBOX/Bills, INBOX/Club"), done)
    }

    @Test
    fun resetIsThereOnlyWhenSomethingIsChanged() {
        show(SidebarUi(changed = true))
        rule.onNodeWithText("Reset").performScrollTo().performClick()
        assertEquals(listOf("reset"), done)
        rule.runOnIdle { ui = SidebarUi() }
        rule.waitForIdle()
        rule.onNodeWithText("Reset").assertDoesNotExist()
    }

    @Test
    fun anAccountThatGoesWhileThePageIsOpenLeavesTheRest() {
        show(SidebarUi(accounts = listOf(account("Home", "Club", "Bills"), account("Work"), account("Club house", "A", "B"))))
        rule.runOnIdle { ui = SidebarUi(accounts = listOf(account("Work"), account("Club house", "A", "B"))) }
        rule.waitForIdle()
        rule.onNodeWithText("Own folders: Home").assertDoesNotExist()
        rule.onNodeWithText("Own folders: Club house").assertExists()
        rule.runOnIdle { ui = SidebarUi(accounts = listOf(account("Work"))) }
        rule.waitForIdle()
        rule.onNodeWithText("Accounts").assertDoesNotExist()
        rule.onNodeWithText("Sent").assertExists()
    }
}
