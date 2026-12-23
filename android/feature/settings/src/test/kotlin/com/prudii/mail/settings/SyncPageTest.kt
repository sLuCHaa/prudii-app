package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiTheme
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

    private fun show(vararg accounts: SyncAccount) = rule.setContent {
        PrudiiTheme { SyncPage(accounts.toList(), NOW, {}, { fetchAll++ }) }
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
        rule.onNodeWithText("Waiting for Wi-Fi").assertIsDisplayed()
        // No time that will not happen.
        rule.onNodeWithText("Next fetch:", substring = true).assertDoesNotExist()
    }

    @Test
    fun neverFetched() {
        show(account(SyncStatus.MANUAL, last = null, next = null))
        rule.onNodeWithText("Not fetched yet").assertIsDisplayed()
        rule.onNodeWithText("Next fetch:", substring = true).assertDoesNotExist()
    }

    @Test
    fun fetchNowButton() {
        show(account(SyncStatus.ON_TIME))
        rule.onNodeWithText("Fetch now").performClick()
        assertEquals(1, fetchAll)
    }
}
