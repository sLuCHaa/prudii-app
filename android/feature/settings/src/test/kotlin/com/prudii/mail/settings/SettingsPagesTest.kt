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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.Palette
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
    fun dynamicOffered() {
        var chosen: Palette? = null
        rule.setContent { PrudiiTheme { DisplayPage(Preferences(dynamicAvailable = true), {}, {}, { chosen = it }) } }
        rule.onNodeWithText("From the wallpaper", substring = true).performClick()
        assertEquals(Palette.SYSTEM, chosen)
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
        var palette by androidx.compose.runtime.mutableStateOf(Palette.TERRACOTTA)
        rule.setContent { PrudiiTheme(DarkMode.LIGHT, palette) { probe() } }
        rule.waitForIdle()
        palette = Palette.SYSTEM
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
}
