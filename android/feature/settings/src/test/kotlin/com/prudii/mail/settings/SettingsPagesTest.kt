package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.dynamicPaletteAvailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun settingsAccount(images: Boolean = false) =
    SettingsAccount("a", "Privat", "a@example.org", 0xFF336699.toInt(), AccountKind.IMAP, true, false, images, false)

private class PagesUpdater : UpdateHost {
    override val versionName = "1.0"
    override val checkDaily = kotlinx.coroutines.flow.MutableStateFlow(true)
    override val state = kotlinx.coroutines.flow.MutableStateFlow<UpdateUi>(UpdateUi.Idle)
    override fun setCheckDaily(on: Boolean) {}
    override fun check() {}
    override fun update() {}
    override fun settle() {}
}

private class PagesHost : SettingsHost {
    override val updater: UpdateHost = PagesUpdater()
    override val accounts = kotlinx.coroutines.flow.flowOf(listOf(settingsAccount()))
    override val notificationsAllowed = kotlinx.coroutines.flow.flowOf(true)
    override val lockScreenDetails = kotlinx.coroutines.flow.flowOf(false)
    override val syncAccounts = kotlinx.coroutines.flow.flowOf(emptyList<SyncAccount>())
    override val preferences = kotlinx.coroutines.flow.flowOf(Preferences())
    override fun setDarkMode(mode: DarkMode) {}
    override fun setAccent(accent: Accent) {}
    override fun setSwipe(right: Boolean, action: SwipeAction) {}
    override fun setStripTracking(on: Boolean) {}
    override fun setHideStarred(on: Boolean) {}
    override fun setRemoteImages(accountId: String, on: Boolean) {}
    override suspend fun storageUse() = StorageUse(0, 0, 0)
    override suspend fun clearAttachments() {}
    override fun setNotify(accountId: String, on: Boolean) {}
    override fun setLockScreenDetails(on: Boolean) {}
    override fun fetchAll() {}
    override fun openChannel(accountId: String) {}
    override fun askForNotifications() {}
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class SettingsPagesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun noDynamicBelow31() {
        assertFalse(dynamicPaletteAvailable(30))
        assertTrue(dynamicPaletteAvailable(31))
        rule.setContent { PrudiiTheme { DisplayPage(Preferences(dynamicAvailable = false), {}, {}, {}) } }
        rule.onNodeWithText("Prudii terracotta").assertIsDisplayed()
        rule.onNodeWithText("From the wallpaper", substring = true).assertDoesNotExist()
    }

    @Test
    fun densityClockAndAccentAreChosen() {
        var density: com.prudii.mail.ui.Density? = null
        var clock: com.prudii.mail.ui.ClockMode? = null
        var accent: Accent? = null
        rule.setContent {
            PrudiiTheme { DisplayPage(Preferences(), {}, {}, { accent = it }, { density = it }, { clock = it }) }
        }
        rule.onNodeWithText("Compact").performScrollTo().performClick()
        rule.onNodeWithText("24 hours").performScrollTo().performClick()
        rule.onNodeWithText("Teal").performScrollTo().performClick()
        assertEquals(com.prudii.mail.ui.Density.COMPACT, density)
        assertEquals(com.prudii.mail.ui.ClockMode.H24, clock)
        assertEquals(Accent.TEAL, accent)
    }

    @Test
    fun mailTextSizeIsChosen() {
        var size: com.prudii.mail.ui.MailTextSize? = null
        rule.setContent {
            PrudiiTheme { PrivacyPage(Preferences(), emptyList(), {}, { _, _ -> }, {}, onTextSize = { size = it }) }
        }
        rule.onNodeWithText("130 %").performScrollTo().performClick()
        assertEquals(com.prudii.mail.ui.MailTextSize.P130, size)
    }

    @Test
    fun languageRowOnlyWhereAndroidHasIt() {
        rule.setContent { PrudiiTheme { DisplayPage(Preferences(languageAvailable = false), {}, {}, {}) } }
        rule.onNodeWithText("Opens the language settings", substring = true).assertDoesNotExist()
    }

    @Test
    fun languageRowOpensAndroid() {
        var opened = 0
        rule.setContent {
            PrudiiTheme { DisplayPage(Preferences(languageAvailable = true), {}, {}, {}, onLanguage = { opened++ }) }
        }
        rule.onNodeWithText("Opens the language settings", substring = true).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun dynamicOffered() {
        var chosen: Accent? = null
        rule.setContent { PrudiiTheme { DisplayPage(Preferences(dynamicAvailable = true), {}, {}, { chosen = it }) } }
        rule.onNodeWithText("From the wallpaper", substring = true).performClick()
        assertEquals(Accent.SYSTEM, chosen)
    }

    @Test
    fun themeAtOnce() {
        var mode by androidx.compose.runtime.mutableStateOf(DarkMode.LIGHT)
        var background = Color.Unspecified
        rule.setContent { PrudiiTheme(mode) { background = MaterialTheme.colorScheme.background } }
        rule.waitForIdle()
        val light = background
        mode = DarkMode.DARK
        rule.waitForIdle()
        assertNotEquals(light, background)
    }

    @Test
    fun greenStaysGreen() {
        var seen = emptyList<Color>()
        @Composable fun probe() { seen = seen + LocalMailColors.current.signal }
        var accent by androidx.compose.runtime.mutableStateOf(Accent.TERRACOTTA)
        rule.setContent { PrudiiTheme(DarkMode.LIGHT, accent) { probe() } }
        rule.waitForIdle()
        accent = Accent.SYSTEM
        rule.waitForIdle()
        assertEquals(seen.first(), seen.last())
    }

    @Test
    fun swipeChoicePerSide() {
        val chosen = mutableListOf<Pair<Boolean, SwipeAction>>()
        rule.setContent { PrudiiTheme { SwipePage(Preferences(), {}, { right, action -> chosen += right to action }) } }
        rule.onNodeWithText("Swipe right").assertIsDisplayed()
        rule.onNodeWithText("Swipe left").assertIsDisplayed()
        rule.onAllNodesWithText("Nothing").assertCountEquals(2)
    }

    @Test
    fun privacy() {
        val images = mutableListOf<Pair<String, Boolean>>()
        var strip: Boolean? = null
        rule.setContent {
            PrudiiTheme { PrivacyPage(Preferences(), listOf(settingsAccount()), {}, { id, on -> images += id to on }, { strip = it }) }
        }
        // There is no switch for trackers, only the text that they are blocked.
        rule.onNodeWithText("Trackers in mails are always blocked", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Privat").performClick()
        assertEquals(listOf("a" to true), images)
        rule.onNodeWithText("Cut tracking from links").performClick()
        assertEquals(false, strip)
    }

    @Test
    fun storage() {
        var cleared = 0
        rule.setContent { PrudiiTheme { StoragePage(StorageUse(2_000_000, 1_000_000, 5_000_000), {}, { cleared++ }) } }
        rule.onNodeWithText("Remove loaded attachments").assertIsEnabled().performClick()
        assertEquals(1, cleared)
    }

    @Test
    fun noAttachmentsNothingToRemove() {
        rule.setContent { PrudiiTheme { StoragePage(StorageUse(2_000_000, 0, 0), {}, {}) } }
        rule.onNodeWithText("Remove loaded attachments").assertIsNotEnabled()
    }

    private fun showRoute(start: String?, backs: () -> Unit = {}, opened: (String) -> Unit = {}) {
        var page by androidx.compose.runtime.mutableStateOf(start)
        pageState = { page = it }
        val model = SettingsViewModel(PagesHost())
        rule.setContent { PrudiiTheme { SettingsRoute(model, page, onOpen = opened, onBack = backs, onOpenSignature = { opened("sig:$it") }) } }
    }

    private var pageState: (String?) -> Unit = {}

    private fun everyPageOpensAndGoesBack() {
        var backs = 0
        showRoute(null, { backs++ })
        val titles = listOf(
            SettingsPages.INBOX to "Inbox",
            SettingsPages.SIGNATURES to "Signatures",
            SettingsPages.APPEARANCE to "Appearance",
            SettingsPages.READING to "Reading",
            SettingsPages.WRITING to "Writing",
            SettingsPages.NOTIFICATIONS to "Notifications and fetching",
            SettingsPages.STORAGE to "Storage and import",
            SettingsPages.UPDATES to "Updates",
        )
        // The list names every page.
        for ((_, title) in titles) rule.onNodeWithText(title).assertIsDisplayed()
        for ((key, title) in titles) {
            rule.runOnIdle { pageState(key) }
            rule.waitForIdle()
            rule.onNodeWithText(title).assertIsDisplayed()
            val before = backs
            rule.onNodeWithContentDescription("Back").performClick()
            assertEquals(before + 1, backs)
        }
    }

    @Test
    fun every_page_opens_and_goes_back() = everyPageOpensAndGoesBack()

    @Test
    @Config(qualifiers = "w700dp-h800dp")
    fun pages_open_at_700dp() = everyPageOpensAndGoesBack()

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun pages_open_at_1280dp() = everyPageOpensAndGoesBack()

    @Test
    fun old_key_opens_new_page() {
        showRoute(SettingsPages.DISPLAY)
        rule.onNodeWithText("Appearance").assertIsDisplayed()
        for ((old, title) in listOf(
            SettingsPages.SWIPE to "Inbox",
            SettingsPages.PRIVACY to "Reading",
            SettingsPages.SYNC to "Notifications and fetching",
            SettingsPages.DISPLAY to "Appearance",
        )) {
            rule.runOnIdle { pageState(old) }
            rule.waitForIdle()
            rule.onNodeWithText(title).assertIsDisplayed()
        }
        // An unknown key shows the list instead of failing.
        rule.runOnIdle { pageState("no-such-page") }
        rule.waitForIdle()
        rule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun inbox_page_has_the_inbox_settings() {
        var starred: Boolean? = null
        var sort: MailSort? = null
        var cleanup: Boolean? = null
        rule.setContent {
            PrudiiTheme { InboxPage(Preferences(), {}, { _, _ -> }, { starred = it }, {}, { cleanup = it }, {}, { sort = it }) }
        }
        rule.onNodeWithText("Hide starred", substring = true).performScrollTo().performClick()
        assertEquals(true, starred)
        rule.onNodeWithText("Count in Spam and Trash").performScrollTo().performClick()
        assertEquals(false, cleanup)
        rule.onNodeWithText("Sender, A to Z").performScrollTo().performClick()
        assertEquals(MailSort.SENDER_ASC, sort)
        rule.onNodeWithText("Unread count in every folder").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun signature_row_opens_that_account() {
        val opened = mutableListOf<String>()
        showRoute(SettingsPages.SIGNATURES, opened = { opened += it })
        rule.onNodeWithText("Privat").performClick()
        assertEquals(listOf("sig:a"), opened)
    }
}
