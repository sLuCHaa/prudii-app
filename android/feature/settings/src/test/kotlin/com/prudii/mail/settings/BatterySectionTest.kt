package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val NOW = 1_800_000_000_000L

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h4000dp-port")
class BatterySectionTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val reported = mutableListOf<BatteryChoices>()

    private fun show(choices: BatteryChoices = BatteryChoices()) = rule.setContent {
        PrudiiTheme {
            Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                BatterySection(choices) { reported += it }
            }
        }
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun introStandsBeforeTheChoices() {
        show()
        val intro = rule.onNodeWithText("How often to fetch is set per account.", substring = true)
        intro.assertIsDisplayed()
        assertTrue(intro.getBoundsInRoot().top < top("All folders"))
        assertTrue(top("Fetching and battery") < intro.getBoundsInRoot().top)
    }

    @Test
    fun defaultsShowToday() {
        show()
        rule.onNodeWithText("Fetching and battery").assertIsDisplayed()
        rule.onNodeWithText("All folders").assertIsSelected()
        rule.onNodeWithText("15 min").assertIsSelected()
        rule.onNodeWithText("Always").assertIsSelected()
        rule.onNodeWithText("Fetch less often in power saving mode").assertIsOff()
        // The hours are only there for "Inbox, spam".
        rule.onNodeWithText("6 h").assertDoesNotExist()
        rule.onNodeWithText("Prudii checks all folders every time.").assertIsDisplayed()
        assertTrue(reported.isEmpty())
    }

    @Test
    fun inboxAndSpamReportsTheValueAndShowsTheHours() {
        show(BatteryChoices(coreFoldersOnly = true))
        rule.onNodeWithText("Inbox, spam").assertIsSelected()
        rule.onNodeWithText("6 h").assertIsSelected()
        rule.onNodeWithText("Other folders come when you tap them.", substring = true).assertIsDisplayed()
        tap("All folders")
        assertEquals(listOf(BatteryChoices(coreFoldersOnly = false)), reported)
    }

    @Test
    fun choosingInboxAndSpamReportsIt() {
        show()
        tap("Inbox, spam")
        assertEquals(listOf(BatteryChoices(coreFoldersOnly = true)), reported)
    }

    @Test
    fun everyChoiceReportsExactlyItsValue() {
        show(BatteryChoices(coreFoldersOnly = true))
        val base = BatteryChoices(coreFoldersOnly = true)
        tap("3 h")
        tap("12 h")
        tap("24 h")
        tap("30 min")
        tap("60 min")
        tap("Once a min.")
        tap("Every 5 min.")
        tap("Fetch less often in power saving mode")
        assertEquals(
            listOf(
                base.copy(restHours = 3), base.copy(restHours = 12), base.copy(restHours = 24),
                base.copy(extraMinutes = 30), base.copy(extraMinutes = 60),
                base.copy(returnMinutes = 1), base.copy(returnMinutes = 5),
                base.copy(slowerInPowerSave = true),
            ),
            reported,
        )
    }

    @Test
    fun theHintFollowsTheReturnChoice() {
        show(BatteryChoices(returnMinutes = 5))
        rule.onNodeWithText("At most every 5 minutes. After the app restarts, always.").assertIsDisplayed()
        rule.onNodeWithText("At most once a minute", substring = true).assertDoesNotExist()
    }

    @Test
    fun theSwitchShowsItsStateAndTheNewText() {
        show(BatteryChoices(slowerInPowerSave = true))
        rule.onNodeWithText("Fetch less often in power saving mode").assertIsOn()
        rule.onNodeWithText("Push is disconnected in power saving mode", substring = true).assertIsDisplayed()
    }

    private fun account(id: String) = SettingsAccount(
        id, "Konto $id", "$id@example.test", 0xFF336699.toInt(), AccountKind.IMAP, true, false, remoteImages = false, wifiOnly = false,
    )

    private fun top(text: String): Dp = rule.onNodeWithText(text).getBoundsInRoot().top

    @Test
    fun theCardStandsBetweenSyncAndThisDevice() {
        val sync = SyncAccount("a", "Konto a", 0xFF336699.toInt(), SyncMode.EVERY_15, SyncStatus.ON_TIME, NOW - 600_000, NOW + 900_000, wifiOnly = false)
        rule.setContent {
            PrudiiTheme {
                NotificationsPage(
                    SettingsState(listOf(account("a")), true, false), { }, { _, _ -> }, { }, { }, { },
                    sync = listOf(sync), now = NOW, device = { Text("Device slot") },
                )
            }
        }
        assertTrue(top("Synchronisation") < top("Fetching and battery"))
        assertTrue(top("Fetching and battery") < top("Device slot"))
    }

    @Test
    fun withoutAccountsThereIsNoCard() {
        rule.setContent {
            PrudiiTheme {
                NotificationsPage(SettingsState(emptyList(), true, false), { }, { _, _ -> }, { }, { }, { }, device = { Text("Device slot") })
            }
        }
        rule.onNodeWithText("Device slot").assertIsDisplayed()
        rule.onNodeWithText("Fetching and battery").assertDoesNotExist()
    }
}
