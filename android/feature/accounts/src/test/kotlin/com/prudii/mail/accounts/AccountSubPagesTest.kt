package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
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

private val SUB_SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port")
private val SMTP = ServerDraft("smtp.example.test", 465, MailSecurity.TLS)

/** The rule page, the server settings and "sign in again" as cards. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountSubPagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private lateinit var model: AccountsViewModel

    // A word that is built, not written, so that nothing here looks like a password.
    private val typed = "x".repeat(8)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(
            accountUi("pop", "Verein", AccountKind.POP3, smtp = SMTP),
            accountUi("days", "Tage", AccountKind.POP3, rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 10), smtp = SMTP),
            accountUi("imap", "Privat", smtp = SMTP),
            accountUi("gmail", "Google", AccountKind.GMAIL, appPassword = true, smtp = SMTP),
            accountUi("g", "Google neu", AccountKind.GMAIL, needsLogin = true),
            accountUi("o", "Outlook", AccountKind.OUTLOOK, needsLogin = true),
            accountUi("bad", "Alt", needsLogin = true, smtp = SMTP),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun open(id: String, size: String = SUB_SIZES.first(), show: AccountsViewModel.() -> Unit) {
        RuntimeEnvironment.setQualifiers("+$size")
        compose.activityRule.scenario.recreate()
        model = AccountsViewModel(host, SavedStateHandle())
        model.open(id)
        model.show()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { AccountsRoute(shown, onClose = {}, onWelcome = {}) } }
        }
        compose.waitForIdle()
    }

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    private fun count(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    private fun shown(text: String) = count(text) > 0

    @Test
    fun ruleSavesOnlyAChangeThatIsValid() {
        for (size in SUB_SIZES) {
            host.rules.clear()
            host.list.value = host.list.value.map { if (it.id == "pop") it.copy(pop3Rule = Pop3Rule()) else it }
            open("pop", size) { openRule() }
            button("Speichern").assertIsNotEnabled()
            compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_FETCH)) }
            compose.waitForIdle()
            button("Speichern").assertIsEnabled()
            // Back to what is stored: nothing to save.
            compose.runOnIdle { model.setRule(Pop3Rule()) }
            compose.waitForIdle()
            button("Speichern").assertIsNotEnabled()

            compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_DAYS, 14)) }
            compose.waitForIdle()
            compose.onNode(hasText("Tage nach dem Abruf", substring = true)).performTextReplacement("0")
            compose.waitForIdle()
            assertTrue(shown("Gib eine Zahl von 1 bis 365 ein."))
            button("Speichern").assertIsNotEnabled()
            compose.onNode(hasText("Tage nach dem Abruf", substring = true)).performTextReplacement("30")
            compose.waitForIdle()
            assertFalse(shown("Gib eine Zahl von 1 bis 365 ein."))
            assertTrue(shown("1 bis 365"))
            button("Speichern").assertIsEnabled().performClick()
            assertEquals(Pop3Rule(Pop3Keep.AFTER_DAYS, 30), host.rules.single().second)
        }
    }

    @Test
    fun daysFieldOnlyWithDays() {
        open("pop") { openRule() }
        assertFalse(shown("Tage nach dem Abruf"))
        button("Nach dem Abruf vom Server löschen").performClick()
        assertFalse(shown("Tage nach dem Abruf"))
        compose.onNode(hasText("Tagen vom Server löschen", substring = true)).performClick()
        compose.waitForIdle()
        assertEquals(Pop3Keep.AFTER_DAYS, model.state.value.rule.keep)
        assertTrue(shown("Tage nach dem Abruf"))
        button("Auf dem Server lassen").performClick()
        compose.waitForIdle()
        assertFalse(shown("Tage nach dem Abruf"))
    }

    @Test
    fun warningOnlyWithADeletingRule() {
        open("pop") { openRule() }
        assertFalse(shown("Vom Server gelöschte Mails verschwinden"))
        compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_FETCH)) }
        compose.waitForIdle()
        assertTrue(shown("Vom Server gelöschte Mails verschwinden"))
        compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.KEEP, withLocal = true)) }
        compose.waitForIdle()
        assertTrue(shown("Vom Server gelöschte Mails verschwinden"))
        assertTrue(shown("Auch hier bereits endgültig gelöschte Mails"))
        compose.runOnIdle { model.setRule(Pop3Rule()) }
        compose.waitForIdle()
        assertFalse(shown("Vom Server gelöschte Mails verschwinden"))
    }

    @Test
    fun soonerHintOnlyWhenMailsAreDueEarlier() {
        open("days") { openRule() }
        assertFalse(shown("Gilt auch für bereits abgerufene Mails"))
        // More days: nothing becomes due earlier.
        compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_DAYS, 20)) }
        compose.waitForIdle()
        assertFalse(shown("Gilt auch für bereits abgerufene Mails"))
        compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_DAYS, 5)) }
        compose.waitForIdle()
        assertTrue(shown("Gilt auch für bereits abgerufene Mails"))
        compose.runOnIdle { model.setRule(Pop3Rule(Pop3Keep.AFTER_FETCH)) }
        compose.waitForIdle()
        assertTrue(shown("Gilt auch für bereits abgerufene Mails"))
    }

    @Test
    fun serversSaveButtons() {
        for (size in SUB_SIZES) {
            open("bad", size) { openServers() }
            button("Prüfen und speichern").assertExists()
            assertFalse(shown("Trotzdem speichern"))
            assertTrue(shown("Eingang, IMAP"))
            assertTrue(shown("Ausgang, SMTP"))
            assertTrue(shown("Nur ändern, wenn du weißt, was du tust."))

            compose.runOnIdle {
                model.setSmtpPort("587")
                host.result = SetupResult.Refused(ServerPart.OUTGOING, null)
                model.saveServers()
            }
            compose.waitForIdle()
            assertTrue(model.state.value.canSaveAnyway)
            button("Trotzdem speichern").assertExists()
            host.changes.clear()
            host.result = SetupResult.Done
            button("Trotzdem speichern").performClick()
            assertTrue(host.changes.single().smtpAnyway)
        }
    }

    @Test
    fun serversSecurityAndPop3() {
        open("pop") { openServers() }
        assertTrue(shown("Eingang, POP3"))
        assertEquals(2, count("SSL/TLS"))
        compose.onAllNodes(hasText("STARTTLS") and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(MailSecurity.STARTTLS, model.state.value.servers!!.security)
        assertEquals(MailSecurity.TLS, model.state.value.servers!!.smtpSecurity)
    }

    @Test
    fun gmailHasNoIncoming() {
        open("gmail") { openServers() }
        assertFalse(shown("Eingang"))
        assertEquals(1, count("SSL/TLS"))
        assertTrue(shown("Ausgang, SMTP"))
        assertTrue(shown("Benutzername"))
        button("Prüfen und speichern").assertExists()
    }

    @Test
    fun signAgainPassword() {
        for (size in SUB_SIZES) {
            open("bad", size) { openSignAgain() }
            assertTrue(shown("Der Anbieter verlangt eine neue Anmeldung"))
            assertTrue(shown("bad@example.test"))
            assertTrue(shown("Passwort"))
            compose.runOnIdle { model.setPassword(typed) }
            button("Neu anmelden").performClick()
            assertEquals(listOf("bad" to typed), host.agains.takeLast(1))
        }
    }

    @Test
    fun signAgainGoogleAndMicrosoft() {
        open("g") { openSignAgain() }
        assertFalse(shown("Passwort"))
        button("Mit Google anmelden").assertIsEnabled().performClick()
        assertEquals("g", host.googleAgains.single().first)

        host.google = false
        open("g") { openSignAgain() }
        button("Mit Google anmelden").assertIsNotEnabled()
        assertTrue(shown("Google-Anmeldung ist auf diesem Gerät nicht möglich"))
        host.google = true

        open("o") { openSignAgain() }
        assertFalse(shown("Passwort"))
        button("Mit Microsoft anmelden").assertIsEnabled()
    }

    @Test
    fun busyOffersCancel() {
        open("bad") { openSignAgain() }
        host.gate = kotlinx.coroutines.CompletableDeferred()
        compose.runOnIdle {
            model.setPassword(typed)
            model.signAgain()
        }
        compose.waitForIdle()
        assertTrue(model.state.value.busy)
        button("Neu anmelden").assertDoesNotExist()
        button("Abbrechen").assertExists()
    }
}
