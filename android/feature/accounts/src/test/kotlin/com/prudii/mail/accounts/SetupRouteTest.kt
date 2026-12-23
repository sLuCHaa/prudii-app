package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val PHONE = "de-w400dp-h800dp-port"
private const val UPRIGHT = "de-w700dp-h1000dp-port"
private const val ACROSS = "de-w1280dp-h800dp-land"

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SetupRouteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dispatcher = UnconfinedTestDispatcher()
    private val host = FakeAccountsHost()
    private lateinit var model: SetupViewModel
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        host.list.value = listOf(account())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun account() = AccountUi(
        id = "a", title = "Privat", address = "me@example.test", kind = AccountKind.IMAP, presetId = "custom",
        color = 0xFF3B82F6.toInt(), user = "me@example.test",
        incoming = ServerDraft("imap.example.test", 993, MailSecurity.TLS), smtp = null, pop3Rule = Pop3Rule(),
        appPassword = false, mode = SyncMode.INSTANT, minutesNow = null, slower = null, needsLogin = false,
        loginSince = null, fetching = false, failing = false,
    )

    private fun draw(qualifiers: String = PHONE, fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        if (!::model.isInitialized) model = SetupViewModel(host, SavedStateHandle()) { "id" }
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { SetupRoute(shown, onClose = { closed++ }, settings = NoDeviceSettings) } }
        }
        compose.waitForIdle()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun part(text: String) = compose.onNode(hasText(text, substring = true))
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun SemanticsNodeInteraction.tap(): SemanticsNodeInteraction {
        val scrolls = generateSequence(fetchSemanticsNode()) { it.parent }
            .any { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        return (if (scrolls) performScrollTo() else this).performClick().also { compose.waitForIdle() }
    }

    private fun connectToGmx() {
        button("GMX").tap()
        compose.onNode(hasText("E-Mail-Adresse") and hasSetTextAction()).performTextInput("me@example.test")
        compose.onNode(hasText("Passwort") and hasSetTextAction()).performTextInput("secret")
        button("Verbinden").tap()
    }

    private fun secure(): Boolean {
        compose.waitForIdle()
        var flags = 0
        compose.activityRule.scenario.onActivity { flags = it.window.attributes.flags }
        return flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    @Test
    fun passwordPagesAreSecure() {
        host.gate = CompletableDeferred()
        host.stepsBeforeGate = listOf(SetupStep.FIND_SERVER)
        draw()
        assertTrue(!secure())
        connectToGmx()
        assertEquals(SetupPage.CHECK, model.state.value.page)
        assertTrue(secure())
        button("Abbrechen").tap()
        assertEquals(SetupPage.SIGN_IN, model.state.value.page)
        assertTrue(secure())
        host.gate!!.complete(Unit)
    }

    @Test
    fun checkSteps() {
        for ((size, scale) in listOf(PHONE to 1f, UPRIGHT to 1f, ACROSS to 1f, PHONE to 2f)) {
            model = SetupViewModel(host, SavedStateHandle()) { "id" }
            host.gate = CompletableDeferred()
            host.stepsBeforeGate = listOf(SetupStep.FIND_SERVER)
            draw(size, scale)
            connectToGmx()

            // Four lines, one after the other; the first one is working.
            part("Server wird gesucht").assertExists()
            part("IMAP-Verbindung wird getestet").assertExists()
            part("Konto wird erstellt").assertExists()
            part("E-Mails werden synchronisiert").assertExists()
            button("Abbrechen").assertIsDisplayed()
            compose.onNode(
                hasText("Server wird gesucht", substring = true) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertExists()

            // Cancelling leads back to the filled fields.
            button("Abbrechen").tap()
            assertEquals(SetupPage.SIGN_IN, model.state.value.page)
            compose.onNode(hasText("E-Mail-Adresse") and hasSetTextAction()).assertExists()
            host.gate!!.complete(Unit)
        }
    }

    @Test
    fun savingCannotBeCancelled() {
        host.gate = CompletableDeferred()
        host.stepsBeforeGate = listOf(SetupStep.FIND_SERVER, SetupStep.SIGN_IN, SetupStep.SAVE)
        draw()
        connectToGmx()

        text("Server gefunden").assertExists()
        text("Anmeldung erfolgreich").assertExists()
        compose.onNode(
            hasText("Konto wird erstellt", substring = true) and
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        ).assertExists()
        button("Abbrechen").assertDoesNotExist()
    }

    @Test
    fun smtpAnyway() {
        host.result = SetupResult.Trouble(ServerPart.OUTGOING, CheckResult.Failed(ConnectionTrouble.UNREACHABLE))
        draw()
        connectToGmx()

        part("Der Ausgangsserver ließ sich nicht nutzen").assertExists()
        button("Erneut versuchen").assertExists()
        button("Trotzdem einrichten").tap()
        assertEquals(true, host.adds.last().third)
    }

    @Test
    fun browserCancelled() {
        host.microsoftGate = CompletableDeferred()
        draw()
        button("Microsoft").tap()
        button("Mit Microsoft anmelden").tap()
        text("Warte auf Anmeldung").assertExists()
        button("Browser erneut öffnen").assertExists()

        // Back from the browser without a sign-in.
        host.microsoftError = MicrosoftAuthException(MicrosoftTrouble.CANCELLED, null)
        host.microsoftGate!!.complete(Unit)
        compose.waitForIdle()

        text("Anmeldung nicht abgeschlossen").assertExists()
        part("Administrator").assertExists()
        part("Fehler").assertDoesNotExist()
        button("Browser erneut öffnen").assertExists()
    }

    @Test
    fun reopeningEndsTheOldAttempt() {
        host.microsoftGate = CompletableDeferred()
        draw()
        button("Microsoft").tap()
        button("Mit Microsoft anmelden").tap()
        button("Browser erneut öffnen").tap()
        assertEquals(2, host.microsoftCalls)

        host.microsoftGate!!.complete(Unit)
        compose.waitForIdle()
        // Only the second attempt goes on: one account.
        assertEquals(1, host.microsoftAdds.size)
    }

    @Test
    fun backLeavesTheRouteFromTheFirstPage() {
        draw()
        assertTrue(closed == 0)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun theFetchPageStaysUntilTheLastPageIsDone() {
        draw()
        connectToGmx()
        assertEquals(SetupPage.FETCH, model.state.value.page)
        assertEquals(0, closed)
        model.next()
        compose.waitForIdle()
        assertEquals(1, closed)
    }
}
