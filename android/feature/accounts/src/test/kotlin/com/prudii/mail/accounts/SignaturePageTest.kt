package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private val PAGE_SIZES = listOf(
    "de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1000dp-h800dp-land", "de-w1280dp-h800dp-land",
)

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SignaturePageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private lateinit var model: AccountsViewModel
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(accountUi("imap", "Privat"))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun draw(size: String = PAGE_SIZES.first(), scale: Float = 1f, dark: Boolean = false) {
        model = AccountsViewModel(host, SavedStateHandle())
        model.open("imap")
        model.openSignature()
        show(size, scale, dark)
    }

    /** Straight to the page, as the settings open it. */
    private fun drawFromSettings() {
        model = AccountsViewModel(host, SavedStateHandle(), only = "imap", entry = AccountEntry.SIGNATURE)
        show(PAGE_SIZES.first())
    }

    private fun show(size: String, scale: Float = 1f, dark: Boolean = false) {
        RuntimeEnvironment.setQualifiers("+$size")
        RuntimeEnvironment.setFontScale(scale)
        compose.activityRule.scenario.recreate()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme(darkMode = if (dark) DarkMode.DARK else DarkMode.LIGHT) {
                    AccountsRoute(shown, onClose = { closed++ }, onWelcome = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun layouts() {
        val runs = PAGE_SIZES.map { Triple(it, 1f, false) } + listOf(Triple(PAGE_SIZES[0], 2f, false), Triple(PAGE_SIZES[0], 1f, true))
        for ((size, scale, dark) in runs) {
            draw(size, scale, dark)
            compose.onNodeWithText("Signatur: Privat").assertExists()
            compose.onNodeWithText("0 / 2000").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Signatur zu neuen E-Mails hinzufügen").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Signatur zu Antworten und Weiterleitungen hinzufügen").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Name beim Senden").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun switchesAreSwitchesForTalkBack() {
        draw()
        val switches = compose.onAllNodes(SemanticsMatcher("switch") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch })
        assertEquals(2, switches.fetchSemanticsNodes().size)
    }

    @Test
    fun typingSaves() {
        draw()
        compose.onNodeWithText("Name beim Senden").performScrollTo().performTextInput("Übung, Alex")
        assertEquals("Übung, Alex", host.senders["imap"]?.name)
        assertTrue(host.senderSaves.isNotEmpty())
    }

    @Test
    fun signatureIsCutAtTheLimit() {
        draw()
        model.setSignature("x".repeat(SIGNATURE_LIMIT + 50))
        compose.waitForIdle()
        assertEquals(SIGNATURE_LIMIT, model.state.value.sender?.signature?.length)
        assertEquals(SIGNATURE_LIMIT, host.senders["imap"]?.signature?.length)
        compose.onNodeWithText("2000 / 2000").performScrollTo().assertExists()
    }

    @Test
    fun switchesSave() {
        draw()
        compose.onNodeWithText("Signatur zu neuen E-Mails hinzufügen").performScrollTo().performClick()
        assertFalse(host.senders["imap"]!!.onNew)
        compose.onNodeWithText("Signatur zu Antworten und Weiterleitungen hinzufügen").performScrollTo().performClick()
        assertFalse(host.senders["imap"]!!.onReply)
    }

    private val withMissingImages =
        "<html><body><p>Alex Example</p><img src=\"sig_files/a.png\"><img src=\"sig_files/b.png\"></body></html>".toByteArray()

    @Test
    fun import_shows_preview_and_missing_images() {
        draw()
        model.importSignature(withMissingImages)
        compose.waitForIdle()
        compose.onNodeWithTag("signature_preview").performScrollTo().assertExists()
        compose.onNodeWithText(
            "2 Bilder fehlen, weil sie neben der Datei lagen. Am PC die Signatur mit eingebetteten Bildern speichern.",
        ).performScrollTo().assertIsDisplayed()
        assertTrue(host.signatureHtmls["imap"]!!.contains("Alex Example"))
        compose.onNodeWithText("0 / 2000").assertDoesNotExist()
    }

    @Test
    fun remove_brings_back_text_field() {
        draw()
        model.importSignature(withMissingImages)
        compose.waitForIdle()
        compose.onNodeWithText("Entfernen").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("signature_preview").assertDoesNotExist()
        compose.onNodeWithText("0 / 2000").performScrollTo().assertIsDisplayed()
        assertFalse(host.signatureHtmls.containsKey("imap"))
    }

    @Test
    fun emptyFileIsNamed() {
        draw()
        model.importSignature("   ".toByteArray())
        compose.waitForIdle()
        assertEquals(SignatureProblem.EMPTY, model.state.value.signatureProblem)
        assertFalse(host.signatureHtmls.containsKey("imap"))
    }

    @Test
    fun backGoesToTheAccount() {
        draw()
        assertTrue(model.back())
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
    }

    @Test
    fun arrowGoesToTheAccount() {
        draw()
        compose.onNodeWithContentDescription("Zurück").performClick()
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
        assertEquals(0, closed)
    }

    @Test
    fun arrowLeavesWhenOpenedFromTheSettings() {
        drawFromSettings()
        compose.onNodeWithText("Signatur: Privat").assertExists()
        compose.onNodeWithContentDescription("Zurück").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun systemBackLeavesWhenOpenedFromTheSettings() {
        drawFromSettings()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun anotherAccountEndsTheWayStraightIn() {
        // On a wide screen the list stands next to the page opened from the settings.
        model = AccountsViewModel(host, SavedStateHandle(), only = "imap", entry = AccountEntry.SIGNATURE)
        model.open("imap")
        model.openSignature()
        assertTrue(model.back())
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
    }

    @Test
    fun toStringHidesText() {
        assertEquals("SenderDraft(redacted)", SenderDraft("Alex", "Sig").toString())
    }
}
