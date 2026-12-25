package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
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

private val CARD_SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port")

/** The signature page as cards: field or preview, the rows to load or remove, the switches and the name. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SignatureCardsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private lateinit var model: AccountsViewModel
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(accountUi("imap", "Privat"), accountUi("other", "Arbeit"))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun open(size: String = CARD_SIZES.first(), html: String? = null, entry: AccountEntry? = null) {
        RuntimeEnvironment.setQualifiers("+$size")
        compose.activityRule.scenario.recreate()
        if (html != null) host.signatureHtmls["imap"] = html
        model = if (entry == null) AccountsViewModel(host, SavedStateHandle()) else AccountsViewModel(host, SavedStateHandle(), only = "imap", entry = entry)
        if (entry == null) {
            model.open("imap")
            model.openSignature()
        }
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { AccountsRoute(shown, onClose = { closed++ }, onWelcome = {}) } }
        }
        compose.waitForIdle()
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun row(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun textFieldWithCounterWhenThereIsNoHtml() {
        for (size in CARD_SIZES) {
            open(size)
            compose.onNodeWithTag("signature_preview").assertDoesNotExist()
            compose.onNodeWithText("0 / 2000").assertIsDisplayed()
            assertTrue(shown("Die Signatur steht unter dem Text"))
            assertFalse(shown("fertiger Block"))
            assertFalse(shown("Entfernen"))
        }
    }

    @Test
    fun previewReplacesTheFieldForHtml() {
        open(html = "<p>Alex Example</p>")
        compose.onNodeWithTag("signature_preview").performScrollTo().assertExists()
        assertFalse(shown("0 / 2000"))
        assertTrue(shown("fertiger Block"))
        assertFalse(shown("Bilder fehlen"))
    }

    @Test
    fun missingImagesAreNamed() {
        open()
        model.importSignature("<p>x</p><img src=\"a.png\">".toByteArray())
        compose.waitForIdle()
        assertTrue(shown("1 Bild fehlt"))
    }

    @Test
    fun everyProblemHasItsText() {
        val texts = mapOf(
            SignatureProblem.EMPTY to "In dieser Datei steht keine Signatur.",
            SignatureProblem.TOO_LARGE to "Die Datei ist zu groß.",
            SignatureProblem.UNREADABLE to "Die Datei konnte nicht gelesen werden.",
        )
        for ((problem, text) in texts) {
            open()
            assertFalse(shown(text))
            when (problem) {
                SignatureProblem.EMPTY -> model.importSignature("  ".toByteArray())
                SignatureProblem.TOO_LARGE -> model.importSignature(ByteArray(1024 * 1024 + 1) { 'a'.code.toByte() })
                SignatureProblem.UNREADABLE -> model.importSignature(null)
            }
            compose.waitForIdle()
            assertEquals(problem, model.state.value.signatureProblem)
            assertTrue(text, shown(text))
        }
    }

    @Test
    fun takeOverOnlyWithASource() {
        open()
        assertTrue(shown("HTML-Datei laden"))
        assertTrue(shown("HTML einfügen"))
        assertFalse(shown("Von anderem Konto übernehmen"))
        host.signatureHtmls["other"] = "<p>Arbeit</p>"
        open()
        row("Von anderem Konto übernehmen").performScrollTo().performClick()
        compose.onNode(hasText("Arbeit") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals("<p>Arbeit</p>", host.signatureHtmls["imap"])
    }

    @Test
    fun removeOnlyWithHtml() {
        open()
        assertFalse(shown("Entfernen"))
        open(html = "<p>x</p>")
        row("Entfernen").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(host.signatureHtmls.containsKey("imap"))
        assertFalse(shown("Entfernen"))
    }

    @Test
    fun twoSwitchesAndTheName() {
        open()
        assertTrue(shown("Einfügen"))
        assertTrue(shown("Absender"))
        row("Signatur zu neuen E-Mails hinzufügen").performScrollTo().performClick()
        assertFalse(host.senders["imap"]!!.onNew)
        assertTrue(host.senders["imap"]!!.onReply)
        row("Signatur zu Antworten und Weiterleitungen hinzufügen").performScrollTo().performClick()
        assertFalse(host.senders["imap"]!!.onReply)
        compose.onNodeWithText("Name beim Senden").performScrollTo().performTextReplacement("Alex")
        assertEquals("Alex", host.senders["imap"]?.name)
        assertTrue(shown("Leer: Der Empfänger sieht nur die Adresse."))
    }

    @Test
    fun arrowCallsOnBack() {
        open()
        compose.onNodeWithContentDescription("Zurück").performClick()
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
        open(entry = AccountEntry.SIGNATURE)
        compose.onNodeWithContentDescription("Zurück").performClick()
        assertEquals(1, closed)
    }
}
