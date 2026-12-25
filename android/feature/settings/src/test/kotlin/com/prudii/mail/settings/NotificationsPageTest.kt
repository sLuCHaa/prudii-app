package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val NOW = 1_800_000_000_000L
private const val PHONE = "w400dp-h800dp-port"
private const val TABLET = "w1000dp-h800dp-land"

private fun account(id: String, notify: Boolean = true, blocked: Boolean = false) = SettingsAccount(
    id, "Konto $id", "$id@example.test", 0xFF336699.toInt(), AccountKind.IMAP, notify, blocked, remoteImages = false, wifiOnly = false,
)

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = PHONE)
class NotificationsPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val notified = mutableListOf<Pair<String, Boolean>>()
    private val channels = mutableListOf<String>()
    private val lock = mutableListOf<Boolean>()
    private var allowed = 0
    private var backs = 0
    private var fetchAll = 0
    private val opened = mutableListOf<String>()

    private fun show(state: SettingsState, sync: List<SyncAccount>? = null) = rule.setContent {
        PrudiiTheme {
            NotificationsPage(
                state, { backs++ }, { id, on -> notified += id to on }, { lock += it }, { channels += it }, { allowed++ },
                sync = sync, now = NOW, onFetchAll = { fetchAll++ }, onOpenFetch = { opened += it },
                device = { Text("Device slot") }, footer = { Text("Footer slot") },
            )
        }
    }

    private fun sync(status: SyncStatus, id: String = "a") =
        SyncAccount(id, "Konto $id", 0xFF336699.toInt(), SyncMode.EVERY_15, status, NOW - 600_000, NOW + 900_000, wifiOnly = false)

    private fun state(vararg accounts: SettingsAccount, allowed: Boolean = true, details: Boolean = false) =
        SettingsState(accounts.toList(), allowed, details)

    @Test
    fun switchPerAccount() {
        show(state(account("a"), account("b", notify = false)))
        rule.onNodeWithText("Konto a").assertIsDisplayed()
        rule.onNodeWithText("Konto a").performClick()
        rule.onNodeWithText("Konto b").performScrollTo().performClick()
        assertEquals(listOf("a" to false, "b" to true), notified)
    }

    @Test
    fun accountSwitchesAreDisabledWhileAllAreOff() {
        rule.setContent {
            PrudiiTheme {
                NotificationsPage(
                    state(account("a")), { }, { id, on -> notified += id to on }, { }, { }, { }, allOff = true,
                )
            }
        }
        rule.onNodeWithText("Konto a").assertIsNotEnabled()
        rule.onNodeWithText("Konto a").performClick()
        assertEquals(emptyList<Pair<String, Boolean>>(), notified)
        rule.onNodeWithText("The choice of each account is kept.", substring = true).assertIsDisplayed()
    }

    @Test
    fun blockedInAndroid() {
        show(state(account("a", blocked = true)))
        rule.onNodeWithText("Android has switched off", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Open in Android").performScrollTo().performClick()
        assertEquals(listOf("a"), channels)
    }

    @Test
    fun notBlockedShowsNoWarning() {
        show(state(account("a")))
        rule.onNodeWithText("Android has switched off", substring = true).assertDoesNotExist()
    }

    @Test
    fun permissionMissing() {
        show(state(account("a"), allowed = false))
        rule.onNodeWithText("Notifications are not allowed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Allow notifications").performClick()
        assertEquals(1, allowed)
    }

    @Test
    fun permissionGivenShowsNoBanner() {
        show(state(account("a")))
        rule.onNodeWithText("Allow notifications").assertDoesNotExist()
    }

    @Test
    fun lockScreenChoice() {
        show(state(account("a")))
        rule.onNodeWithText("Hide sender and subject").performScrollTo().assertIsSelected()
        rule.onNodeWithText("Show sender and subject").performScrollTo().performClick()
        assertEquals(listOf(true), lock)
    }

    @Test
    fun lockScreenShownIsSelected() {
        show(state(account("a"), details = true))
        rule.onNodeWithText("Show sender and subject").performScrollTo().assertIsSelected()
    }

    @Test
    fun backButtonLeaves() {
        show(state(account("a")))
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
    }

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun worksOnATablet() {
        show(state(account("a"), account("b", blocked = true)))
        rule.onNodeWithText("Konto b").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "$PHONE-night")
    fun worksInTheDark() {
        show(state(account("a"), allowed = false))
        rule.onNodeWithText("Allow notifications").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "de-$PHONE")
    fun germanTexts() {
        show(state(account("a")))
        rule.onNodeWithText("Benachrichtigungen und Abruf").assertIsDisplayed()
    }

    @Test
    fun fetchSectionFetchesAllAndOpensAnAccount() {
        show(state(account("a"), account("b")), sync = listOf(sync(SyncStatus.ON_TIME), sync(SyncStatus.FAILING, "b")))
        rule.onNodeWithText("Fetch now").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, fetchAll)
        rule.onNode(hasText("Last fetch:", substring = true) and hasText("Konto b", substring = true)).performScrollTo().performClick()
        assertEquals(listOf("b"), opened)
    }

    @Test
    fun fetchNowIsOffWhileOneIsFetching() {
        show(state(account("a")), sync = listOf(sync(SyncStatus.FETCHING)))
        rule.onNodeWithText("Fetch now").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun noFetchSectionWithoutAccounts() {
        show(state(), sync = emptyList())
        rule.onNodeWithText("Fetch now").assertDoesNotExist()
    }

    @Test
    fun deviceAndFooterSlotsAreShown() {
        show(state(account("a")))
        rule.onNodeWithText("Device slot").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Footer slot").performScrollTo().assertIsDisplayed()
    }
}
