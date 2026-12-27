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
        rule.setContent { PrudiiTheme { SettingsRoute(model, page, onOpen = opened, onBack = backs, onOpenSignature = { opened("sig:$it") }) {
            SettingsHomeRoute(model, HomeActions(opened, {}, {}, {}, backs))
        } } }
    }

    private var pageState: (String?) -> Unit = {}

    private fun everyPageOpensAndGoesBack() {
        var backs = 0
        showRoute(null, { backs++ })
        val titles = listOf(
            SettingsPages.INBOX to "Inbox",
            SettingsPages.SIGNATURES to "Writing and signatures",
            SettingsPages.APPEARANCE to "Appearance",
            SettingsPages.SIDEBAR to "Sidebar",
            SettingsPages.READING to "Reading",
            SettingsPages.WRITING to "Writing and signatures",
            SettingsPages.NOTIFICATIONS to "Notifications and fetching",
            SettingsPages.STORAGE to "Storage and import",
            SettingsPages.UPDATES to "Updates",
        )
        // The overview names every page; the signatures belong to "Writing".
        for ((key, title) in titles) if (key != SettingsPages.SIGNATURES) rule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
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
    fun the_old_signatures_key_is_the_writing_page() {
        assertEquals(SettingsPages.WRITING, SettingsPages.canonical(SettingsPages.SIGNATURES))
        assertEquals(SettingsPages.WRITING, rowOf(SettingsPages.SIGNATURES))
        showRoute(SettingsPages.SIGNATURES)
        rule.onNodeWithText("Font for writing").assertIsDisplayed()
    }

    @Test
    fun signature_row_opens_that_account() {
        val opened = mutableListOf<String>()
        showRoute(SettingsPages.WRITING, opened = { opened += it })
        rule.onNodeWithText("Privat").performScrollTo().performClick()
        assertEquals(listOf("sig:a"), opened)
    }

    @Test
    fun the_license_pages_lie_above_the_about_row() {
        assertEquals(SettingsPages.ABOUT, rowOf(SettingsPages.LICENSE))
        assertEquals(SettingsPages.ABOUT, rowOf(SettingsPages.LICENSES))
        assertEquals(SettingsPages.LICENSES, SettingsPages.canonical(SettingsPages.LICENSES))
        showRoute(SettingsPages.LICENSES)
        rule.onNodeWithText("Third-party licenses").assertIsDisplayed()
        rule.onNodeWithText("jsoup").assertIsDisplayed()
    }

    @Test
    fun the_about_page_has_name_license_and_links() {
        showRoute(SettingsPages.ABOUT)
        rule.onNodeWithText("Prudii Mail").assertIsDisplayed()
        rule.onNodeWithText("Prudii Source-Available License").assertIsDisplayed()
        rule.onNodeWithText("prudii.com").assertIsDisplayed()
        rule.onNodeWithText("Third-party licenses").assertIsDisplayed()
    }
}
