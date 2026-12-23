package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private val SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1280dp-h800dp-land")

@RunWith(RobolectricTestRunner::class)
class FetchChoiceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chosen = mutableListOf<SyncMode>()
    private val wifi = mutableListOf<Boolean>()

    private fun draw(
        kind: AccountKind,
        mode: SyncMode,
        minutesNow: Int? = null,
        slower: SlowReason? = null,
        size: String = SIZES.first(),
        fontScale: Float = 1f,
        wifiOnly: Boolean? = null,
    ) {
        RuntimeEnvironment.setQualifiers("+$size")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        FetchChoice(kind, mode, minutesNow, slower, wifiOnly = wifiOnly, onWifiOnly = { wifi += it }) { chosen += it }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun part(text: String) = compose.onNode(hasText(text, substring = true))

    @Test
    fun choicesPerKind() {
        for (kind in listOf(AccountKind.IMAP, AccountKind.GMAIL, AccountKind.OUTLOOK)) {
            assertEquals(listOf(FetchOption.INSTANT, FetchOption.INTERVAL, FetchOption.MANUAL), fetchOptions(kind))
        }
        assertEquals(listOf(FetchOption.INTERVAL, FetchOption.MANUAL), fetchOptions(AccountKind.POP3))

        for (size in SIZES) {
            draw(AccountKind.IMAP, SyncMode.INSTANT, size = size)
            compose.onNodeWithText("Sofort").assertExists()
            part("Neue Mails kommen, sobald sie eintreffen.").assertExists()
            compose.onNodeWithText("In Abständen").assertExists()
            part("Alle 5, 15, 30 oder 60 Minuten.").assertExists()
            compose.onNodeWithText("Von Hand").assertExists()
            part("Prudii ruft nur ab, wenn du es sagst.").assertExists()
            part("IMAP ist schneller").assertDoesNotExist()
        }

        draw(AccountKind.POP3, SyncMode.EVERY_5)
        compose.onNodeWithText("Sofort").assertDoesNotExist()
        part("Alle 5, 15, 30 oder 60 Minuten.").assertExists()
        part("POP3 kennt kein Sofort. Mit IMAP kommen neue Mails schneller.").assertExists()
    }

    @Test
    fun wifiOnlySwitch() {
        draw(AccountKind.IMAP, SyncMode.EVERY_15)
        compose.onNodeWithText("Nur im WLAN").assertDoesNotExist()

        draw(AccountKind.IMAP, SyncMode.EVERY_15, wifiOnly = false)
        compose.onNodeWithText("Nur im WLAN").performScrollTo().performClick()
        draw(AccountKind.IMAP, SyncMode.INSTANT, wifiOnly = true)
        compose.onNodeWithText("Nur im WLAN").performScrollTo().performClick()
        assertEquals(listOf(true, false), wifi)

        // By hand nothing is fetched by itself, so there is nothing to hold back.
        draw(AccountKind.IMAP, SyncMode.MANUAL, wifiOnly = true)
        compose.onNodeWithText("Nur im WLAN").assertDoesNotExist()
    }

    @Test
    fun theChoiceIsPassedOn() {
        draw(AccountKind.IMAP, SyncMode.INSTANT)
        compose.onNodeWithText("Von Hand").performScrollTo().performClick()
        compose.onNodeWithText("In Abständen").performScrollTo().performClick()
        compose.onNodeWithText("Sofort").performScrollTo().performClick()
        assertEquals(listOf(SyncMode.MANUAL, SyncMode.EVERY_15, SyncMode.INSTANT), chosen)

        chosen.clear()
        draw(AccountKind.IMAP, SyncMode.EVERY_15)
        compose.onNode(hasText("30 Minuten") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf(SyncMode.EVERY_30), chosen)

        // The minutes only show while the intervals are chosen.
        draw(AccountKind.IMAP, SyncMode.INSTANT)
        compose.onNodeWithText("30 Minuten").assertDoesNotExist()
    }

    @Test
    fun suggestion() {
        assertEquals(SyncMode.INSTANT, suggestedMode(AccountKind.IMAP))
        assertEquals(SyncMode.INSTANT, suggestedMode(AccountKind.GMAIL))
        assertEquals(SyncMode.INSTANT, suggestedMode(AccountKind.OUTLOOK))
        assertEquals(SyncMode.EVERY_5, suggestedMode(AccountKind.POP3))

        draw(AccountKind.GMAIL, SyncMode.INSTANT)
        part("Vorschlag für dieses Konto.").assertExists()
        part("Vorschlag für dieses Konto: 5 Minuten").assertDoesNotExist()

        draw(AccountKind.POP3, SyncMode.EVERY_5)
        part("Vorschlag für dieses Konto: 5 Minuten.").assertExists()
    }

    @Test
    fun realPace() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            draw(AccountKind.IMAP, SyncMode.INSTANT, 15, SlowReason.NEEDS_BATTERY_ACCESS, size, scale)
            part("Zurzeit alle 15 Minuten").performScrollTo().assertIsDisplayed()
            part("Ohne Akku-Freigabe").assertExists()

            draw(AccountKind.IMAP, SyncMode.INSTANT, 5, SlowReason.NO_IDLE, size, scale)
            part("Zurzeit alle 5 Minuten").performScrollTo().assertIsDisplayed()
            part("So geht es").assertDoesNotExist()
        }

        draw(AccountKind.OUTLOOK, SyncMode.INSTANT, 2, SlowReason.NO_IDLE)
        part("Zurzeit alle 2 Minuten").assertExists()
        part("Einstellungen → E-Mail → Weiterleitung und IMAP").assertDoesNotExist()
        compose.onNodeWithText("So geht es").performScrollTo().performClick()
        part("Einstellungen → E-Mail → Weiterleitung und IMAP").assertExists()

        draw(AccountKind.POP3, SyncMode.INSTANT, 5, SlowReason.POP3_HAS_NO_INSTANT)
        part("Zurzeit alle 5 Minuten").assertExists()

        // Nothing is slower: no line.
        draw(AccountKind.IMAP, SyncMode.EVERY_30)
        part("Zurzeit").assertDoesNotExist()
        draw(AccountKind.IMAP, SyncMode.INSTANT)
        part("Zurzeit").assertDoesNotExist()
    }
}
