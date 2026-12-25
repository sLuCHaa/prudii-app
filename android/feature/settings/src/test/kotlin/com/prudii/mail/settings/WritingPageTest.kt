package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.data.AccountKind
import com.prudii.mail.ui.ComposeFont
import com.prudii.mail.ui.DEFAULT_COMPOSE_SIZE
import com.prudii.mail.ui.DEFAULT_UNDO_SECONDS
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.family
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun writer(id: String, title: String) =
    SettingsAccount(id, title, "$id@example.org", 0xFF336699.toInt(), AccountKind.IMAP, true, false, false, false)

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class WritingPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var seconds: Int? = null
    private var font: ComposeFont? = null
    private var size: Int? = null
    private val opened = mutableListOf<String>()

    private fun show(
        prefs: Preferences = Preferences(),
        accounts: List<SettingsAccount> = listOf(writer("a", "Privat")),
        signatures: Map<String, SignatureHint> = emptyMap(),
    ) {
        rule.setContent {
            PrudiiTheme { WritingPage(prefs, accounts, signatures, {}, { opened += it }, { seconds = it }, { font = it }, { size = it }) }
        }
    }

    @Test
    fun everySettingIsThereWithItsDefault() {
        assertEquals(5, DEFAULT_UNDO_SECONDS)
        show()
        rule.onNode(hasText("5 s") and isSelectable()).performScrollTo().assertIsSelected()
        rule.onNode(hasText("$DEFAULT_COMPOSE_SIZE pt") and isSelectable()).performScrollTo().assertIsSelected()
        rule.onNode(hasText("Font for writing") and hasText("Prudii")).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("A sent mail can be taken back for 5 seconds.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theWaitAndTheSizeAreSet() {
        show()
        rule.onNode(hasText("30 s") and isSelectable()).performScrollTo().performClick()
        rule.onNode(hasText("16 pt") and isSelectable()).performScrollTo().performClick()
        assertEquals(30, seconds)
        assertEquals(16, size)
    }

    @Test
    fun noWaitIsSaidInWords() {
        show(Preferences(undoSendSeconds = 0))
        rule.onNode(hasText("None") and isSelectable()).performScrollTo().assertIsSelected()
        rule.onNodeWithText("No wait: send at once").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theFontIsPickedFromAllSeven() {
        show()
        rule.onNodeWithText("Font for writing").performScrollTo().performClick()
        for (each in ComposeFont.entries) assertTrue(rule.onAllNodesWithText(each.label).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("Georgia").performClick()
        assertEquals(ComposeFont.GEORGIA, font)
    }

    @Test
    fun everyFontHasAFamilyOrTheThemesOwn() {
        assertNull(ComposeFont.PRUDII.family)
        assertTrue(ComposeFont.entries.filter { it != ComposeFont.PRUDII }.all { it.family != null })
    }

    @Test
    fun eachAccountSaysWhatItHasAndOpensItsSignature() {
        show(
            accounts = listOf(writer("a", "Privat"), writer("b", "Arbeit"), writer("c", "Verein")),
            signatures = mapOf("a" to SignatureHint.Text("Anna · Gartenweg 1"), "b" to SignatureHint.Html),
        )
        rule.onNodeWithText("Anna · Gartenweg 1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("HTML signature").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("No signature").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Arbeit").performScrollTo().performClick()
        assertEquals(listOf("b"), opened)
    }

    @Test
    fun noAccountsSaysSo() {
        show(accounts = emptyList())
        rule.onNodeWithText("There is no account yet. Add one first.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theHintNeverShowsTheText() {
        val text = "Geheim " + "x".repeat(10)
        assertFalse(SignatureHint.Text(text).toString().contains("Geheim"))
    }
}
