package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class LookPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var mode: DarkMode? = null
    private var accent: Accent? = null
    private var density: Density? = null
    private var clock: ClockMode? = null
    private var language = 0

    private fun show(prefs: Preferences = Preferences()) {
        rule.setContent {
            PrudiiTheme { LookPage(prefs, {}, { mode = it }, { accent = it }, { density = it }, { clock = it }, { language++ }) }
        }
    }

    @Test
    fun everySettingIsThereWithItsDefault() {
        show()
        rule.onNodeWithText("Follow the system").performScrollTo().assertIsSelected()
        rule.onNodeWithContentDescription("Prudii terracotta").performScrollTo().assertIsSelected()
        rule.onNodeWithText("Medium").performScrollTo().assertIsSelected()
        rule.onNodeWithText("As the device").performScrollTo().assertIsSelected()
        // The name of the chosen colour stands beside the circles.
        rule.onNodeWithText("Prudii terracotta").assertIsDisplayed()
    }

    @Test
    fun theChoicesAreSet() {
        show()
        rule.onNodeWithText("Dark").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Teal").performScrollTo().performClick()
        rule.onNodeWithText("Compact").performScrollTo().performClick()
        rule.onNodeWithText("24 hours").performScrollTo().performClick()
        assertEquals(DarkMode.DARK, mode)
        assertEquals(Accent.TEAL, accent)
        assertEquals(Density.COMPACT, density)
        assertEquals(ClockMode.H24, clock)
    }

    @Test
    fun everyColourHasASpokenName() {
        show(Preferences(dynamicAvailable = true))
        for (name in listOf("Blue", "Purple", "Green", "Teal", "Orange", "Pink", "Red", "Amber", "From the wallpaper")) {
            rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun theWallpaperIsOfferedOnlyWhereAndroidHasIt() {
        show(Preferences(dynamicAvailable = false))
        rule.onNodeWithContentDescription("From the wallpaper").assertDoesNotExist()
    }

    @Test
    fun theWallpaperIsChosen() {
        show(Preferences(dynamicAvailable = true))
        rule.onNodeWithContentDescription("From the wallpaper").performScrollTo().performClick()
        assertEquals(Accent.SYSTEM, accent)
    }

    @Test
    fun languageOnlyWhereAndroidHasIt() {
        show(Preferences(languageAvailable = false))
        rule.onNodeWithText("Opens the language settings", substring = true).assertDoesNotExist()
    }

    @Test
    fun languageOpensAndroid() {
        show(Preferences(languageAvailable = true))
        rule.onNodeWithText("Opens the language settings", substring = true).performScrollTo().performClick()
        assertEquals(1, language)
    }

    @Test
    fun theGreenNoteStays() {
        show()
        rule.onNodeWithText("Green for safe", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSampleListIsSilentForScreenReaders() {
        show()
        rule.onNodeWithText("Anna Example").assertDoesNotExist()
    }
}
