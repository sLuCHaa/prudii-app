package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.SyncEnd
import com.prudii.mail.ui.SyncRun
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val NOW = 1_800_000_000_000L

private fun account(status: SyncStatus, last: Long? = NOW - 600_000, next: Long? = NOW + 900_000, title: String = "Konto") =
    SyncAccount("a", title, 0xFF336699.toInt(), SyncMode.EVERY_15, status, last, next, wifiOnly = true)

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class SyncPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var fetchAll = 0
    private val opened = mutableListOf<String>()

    private fun show(vararg accounts: SyncAccount) = rule.setContent {
        PrudiiTheme {
            SettingsPane("Seite", null, "Back") { SyncSection(accounts.toList(), NOW, { fetchAll++ }, { opened += it }) }
        }
    }

    @Test
    fun lastAndNext() {
        show(account(SyncStatus.ON_TIME))
        rule.onNodeWithText("Last fetch:", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Next fetch:", substring = true).assertIsDisplayed()
    }

    @Test
    fun honestTexts() {
        show(account(SyncStatus.WAITING_FOR_WIFI))
        rule.onNodeWithText("Waiting for Wi-Fi", substring = true).assertIsDisplayed()
        // No time that will not happen.
        rule.onNodeWithText("Next fetch:", substring = true).assertDoesNotExist()
    }

    @Test
    fun neverFetched() {
        show(account(SyncStatus.MANUAL, last = null, next = null))
        rule.onNodeWithText("Not fetched yet", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Next fetch:", substring = true).assertDoesNotExist()
    }

    @Test
    fun theRowKeepsItsPlaceWhenTheFetchEnds() {
        var one by mutableStateOf(account(SyncStatus.FETCHING).copy(run = SyncRun(running = true, asked = true)))
        rule.setContent { PrudiiTheme { SettingsPane("Seite", null, "Back") { SyncSection(listOf(one), NOW, {}, {}) } } }
        val before = rule.onNodeWithText("Konto").getBoundsInRoot()
        rule.runOnUiThread { one = account(SyncStatus.ON_TIME).copy(run = SyncRun(ended = 1, arrived = 3, last = SyncEnd.OK)) }
        rule.waitForIdle()
        assertEquals(before.top, rule.onNodeWithText("Konto").getBoundsInRoot().top)
    }

    @Test
    fun fetchNowButton() {
        show(account(SyncStatus.ON_TIME))
        rule.onNodeWithText("Fetch now").performClick()
        assertEquals(1, fetchAll)
    }

    @Test
    fun fetchNowIsOffWhileOneIsFetching() {
        show(account(SyncStatus.FETCHING))
        rule.onNodeWithText("Fetch now").assertIsNotEnabled()
        rule.onNodeWithText("Fetch now").performClick()
        assertEquals(0, fetchAll)
    }

    @Test
    fun aLineOpensTheFetchChoiceOfItsAccount() {
        show(account(SyncStatus.ON_TIME, title = "Privat"))
        rule.onNodeWithText("Privat").performClick()
        assertEquals(listOf("a"), opened)
    }
}
