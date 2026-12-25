package com.prudii.mail.accounts

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private val AGAIN_SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1280dp-h800dp-land")
private val OUTGOING = ServerDraft("smtp.example.test", 465, MailSecurity.TLS)

private class QuietSettings : DeviceSettings {
    override fun askForBattery() = true

    override fun openSleepSettings() = true

    override fun openNotificationSettings() = true
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SignInAgainTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private lateinit var model: AccountsViewModel
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(
            accountUi("bad", "Alt", needsLogin = true, smtp = OUTGOING),
            accountUi("slow", "Langsam", failing = true, smtp = OUTGOING),
            accountUi("g", "Google", AccountKind.GMAIL, needsLogin = true),
            accountUi("o", "Outlook", AccountKind.OUTLOOK, needsLogin = true),
            accountUi("p", "Verein", AccountKind.POP3, smtp = OUTGOING),
            accountUi("old", "Test-App"),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun draw(size: String = AGAIN_SIZES.first(), scale: Float = 1f) {
        RuntimeEnvironment.setQualifiers("+$size")
        RuntimeEnvironment.setFontScale(scale)
        compose.activityRule.scenario.recreate()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme { AccountsRoute(shown, QuietSettings(), onAdd = {}, onClose = { closed++ }, onWelcome = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun open(id: String, size: String = AGAIN_SIZES.first(), scale: Float = 1f) {
        model = AccountsViewModel(host, SavedStateHandle())
        model.open(id)
        draw(size, scale)
    }

    private val every = listOf(AGAIN_SIZES[0] to 1f, AGAIN_SIZES[1] to 1f, AGAIN_SIZES[2] to 1f, AGAIN_SIZES[0] to 2f)

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun problem() = (model.state.value.problem as? SetupProblem.Failed)?.result

    @Test
    fun buttonsOnTheAccountPage() {
        for ((size, scale) in every) {
            open("bad", size, scale)
            button("Neu anmelden").performScrollTo().performClick()
            assertEquals(AccountsPage.SIGN_AGAIN, model.state.value.page)
            assertTrue(shown("Der Anbieter verlangt eine neue Anmeldung"))
            assertTrue(shown("Passwort"))

            open("slow", size, scale)
            assertFalse(shown("Neu anmelden"))
            button("Jetzt versuchen").performScrollTo().performClick()
            assertEquals("slow", host.fetches.last())
        }
    }

    @Test
    fun again() {
        open("bad")
        model.openSignAgain()
        // Nothing typed: no attempt.
        model.signAgain()
        assertTrue(host.agains.isEmpty())
        assertEquals(setOf(SetupField.PASSWORD), model.state.value.errors)

        host.result = SetupResult.Refused(ServerPart.INCOMING, null)
        model.setPassword("wrong")
        model.signAgain()
        // One attempt for one tap; the account stays on its page.
        assertEquals(listOf("bad" to "wrong"), host.agains)
        assertEquals(AccountsPage.SIGN_AGAIN, model.state.value.page)
        assertEquals(host.result, problem())
        assertTrue(SetupField.PASSWORD in model.state.value.errors)
        assertFalse(model.state.value.busy)

        host.result = SetupResult.Done
        model.setPassword("right")
        model.signAgain()
        assertEquals(listOf("bad" to "wrong", "bad" to "right"), host.agains)
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
        assertEquals("", model.state.value.password)
        assertNull(model.state.value.problem)
    }

    @Test
    fun signInPagesLookRight() {
        for ((size, scale) in every) {
            open("bad", size, scale)
            model.openSignAgain()
            compose.waitForIdle()
            assertTrue(shown("Passwort"))
            open("g", size, scale)
            model.openSignAgain()
            compose.waitForIdle()
            button("Mit Google anmelden").assertExists()
            assertFalse(shown("Passwort"))
            open("o", size, scale)
            model.openSignAgain()
            compose.waitForIdle()
            button("Mit Microsoft anmelden").assertExists()
        }
    }

    @Test
    fun againWithGoogleAndMicrosoft() {
        open("g")
        model.openSignAgain()
        model.signAgainWithGoogle()
        assertEquals(listOf(Triple("g", "g@example.test", "token")), host.googleAgains)
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)

        open("o")
        model.openSignAgain()
        host.login = MicrosoftLogin("login", "o@example.test")
        compose.activityRule.scenario.onActivity { model.signAgainWithMicrosoft(it) }
        assertEquals(listOf("o" to host.login), host.microsoftAgains)
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)

        // Another mailbox: it says so and stays.
        host.result = SetupResult.OtherAccount
        model.openSignAgain()
        compose.activityRule.scenario.onActivity { model.signAgainWithMicrosoft(it) }
        assertEquals(AccountsPage.SIGN_AGAIN, model.state.value.page)
        assertEquals(SetupResult.OtherAccount, problem())
    }

    @Test
    fun arrowLeavesWhenOpenedFromTheNotification() {
        model = AccountsViewModel(host, SavedStateHandle(), signAgainFor = "bad")
        draw()
        assertEquals(AccountsPage.SIGN_AGAIN, model.state.value.page)
        compose.onNodeWithContentDescription("Zurück").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun passwordPagesStayOutOfScreenshots() {
        open("bad")
        val secure = { compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
        assertFalse(secure())
        model.openSignAgain()
        compose.waitForIdle()
        assertTrue(secure())
        model.back()
        compose.waitForIdle()
        assertFalse(secure())
        model.openServers()
        compose.waitForIdle()
        assertTrue(secure())
        model.setPassword("hunter2")
        assertFalse(model.state.value.toString().contains("hunter2"))
    }

    @Test
    fun hostNeedsPassword() {
        open("bad")
        model.openServers()
        model.setHost("imap2.example.test")
        model.saveServers()
        // The field is marked, nothing is sent.
        assertTrue(host.changes.isEmpty())
        assertEquals(setOf(SetupField.PASSWORD), model.state.value.errors)
        assertEquals(SetupResult.PasswordNeeded, problem())

        model.setHost("imap.example.test")
        model.setSmtpHost("smtp2.example.test")
        model.saveServers()
        assertTrue(host.changes.isEmpty())

        // Only port and security: the saved password is enough.
        model.setSmtpHost("smtp.example.test")
        model.setPort("143")
        model.setSecurity(MailSecurity.STARTTLS)
        model.saveServers()
        val change = host.changes.single()
        assertEquals("", change.password)
        assertEquals(ServerDraft("imap.example.test", 143, MailSecurity.STARTTLS), change.incoming)
        assertEquals(OUTGOING, change.smtp)
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)

        // A typed password goes along.
        model.openServers()
        model.setUser("other@example.test")
        model.setPassword("secret")
        model.saveServers()
        assertEquals("secret", host.changes.last().password)
        assertEquals("other@example.test", host.changes.last().user)
    }

    @Test
    fun badEntries() {
        open("bad")
        model.openServers()
        model.setHost("not a host")
        model.setPort("")
        model.setSmtpHost("not a host")
        model.setSmtpPort("")
        model.setUser(" ")
        model.saveServers()
        assertTrue(host.changes.isEmpty())
        assertEquals(
            setOf(SetupField.HOST, SetupField.PORT, SetupField.SMTP_HOST, SetupField.SMTP_PORT, SetupField.USER),
            model.state.value.errors,
        )
    }

    @Test
    fun newMailbox() {
        open("bad")
        host.waiting["bad"] = 3
        model.openServers()
        model.setHost("imap2.example.test")
        model.setPassword("secret")
        model.saveServers()
        // The waiting actions are asked about before anything is checked.
        assertEquals(3, model.state.value.moveWaiting)
        assertTrue(host.changes.isEmpty())
        model.cancelMove()
        assertNull(model.state.value.moveWaiting)
        assertTrue(host.changes.isEmpty())
        model.saveServers()
        model.confirmMove()
        assertEquals(1, host.changes.size)
        assertEquals("imap2.example.test", host.changes.single().incoming.host)

        // Nothing waits: no question. POP3 keeps its mails: no question either.
        open("bad")
        host.waiting["bad"] = 0
        model.openServers()
        model.setHost("imap3.example.test")
        model.setPassword("secret")
        model.saveServers()
        assertEquals(2, host.changes.size)
        open("p")
        host.waiting["p"] = 4
        model.openServers()
        model.setHost("pop2.example.test")
        model.setPassword("secret")
        model.saveServers()
        assertEquals(3, host.changes.size)
        assertNull(model.state.value.moveWaiting)
    }

    @Test
    fun hintsOnTheServersPage() {
        for ((size, scale) in every) {
            open("bad", size, scale)
            model.openServers()
            compose.waitForIdle()
            assertFalse(shown("neu geladen"))
            model.setHost("imap2.example.test")
            compose.waitForIdle()
            assertTrue(shown("neu geladen"))
            assertTrue(shown("Nur ändern, wenn du weißt, was du tust."))
            button("Prüfen und speichern").assertExists()

            open("p", size, scale)
            model.openServers()
            model.setHost("pop2.example.test")
            compose.waitForIdle()
            assertTrue(shown("doppelt"))
        }
    }

    @Test
    fun onlySmtpFailsThenSavesAnyway() {
        open("bad")
        model.openServers()
        model.setSmtpPort("587")
        host.result = SetupResult.Refused(ServerPart.OUTGOING, null)
        model.saveServers()
        assertTrue(model.state.value.canSaveAnyway)
        assertFalse(host.changes.single().smtpAnyway)
        host.result = SetupResult.Done
        model.saveServers(anyway = true)
        assertTrue(host.changes.last().smtpAnyway)
        assertEquals(587, host.changes.last().smtp!!.port)
    }

    @Test
    fun oldAccountWithoutSmtp() {
        for ((size, scale) in every) {
            open("old", size, scale)
            assertTrue(shown("Postausgang fehlt"))
            button("Server-Einstellungen").performScrollTo().performClick()
            assertTrue(shown("Du kannst ihn später nachtragen"))
        }
        // Left empty, it stays missing and the rest can be saved.
        model.setPort("143")
        model.saveServers()
        assertNull(host.changes.single().smtp)

        // Filled in later: the new server needs the password.
        model.openServers()
        model.setSmtpHost("smtp.example.test")
        model.saveServers()
        assertEquals(1, host.changes.size)
        model.setPassword("secret")
        model.saveServers()
        assertEquals(OUTGOING, host.changes.last().smtp)
    }

    @Test
    fun serversFormIsRestored() {
        val saved = SavedStateHandle()
        val first = AccountsViewModel(host, saved)
        first.open("bad")
        first.openServers()
        first.setPassword("secret")
        val again = AccountsViewModel(host, saved)
        assertEquals(AccountsPage.SERVERS, again.state.value.page)
        assertEquals("", again.state.value.password)
    }
}
