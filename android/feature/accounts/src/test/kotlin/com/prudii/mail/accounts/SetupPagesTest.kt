package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.data.MailSecurity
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

private const val PHONE = "de-w400dp-h800dp-port"
private const val UPRIGHT = "de-w700dp-h1000dp-port"
private const val ACROSS = "de-w1280dp-h800dp-land"
private val SIZES = listOf(PHONE, UPRIGHT, ACROSS)

private const val KEEP = "Auf dem Server lassen"
private const val AFTER_FETCH = "Nach dem Abruf vom Server löschen"
private const val WARNING = "Handy, Tablet, PC und Webmail"

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SetupPagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dispatcher = UnconfinedTestDispatcher()
    private val host = FakeAccountsHost()
    private lateinit var model: SetupViewModel

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun draw(qualifiers: String = PHONE, fontScale: Float = 1f, saved: SavedStateHandle = SavedStateHandle()) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        model = SetupViewModel(host, saved) { "id" }
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme { SetupFormPage(shown, onClose = {}, onGoogle = {}, onMicrosoft = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun redraw(qualifiers: String, fontScale: Float) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme { SetupFormPage(shown, onClose = {}, onGoogle = {}, onMicrosoft = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    /** The first one: incoming and outgoing server have the same labels. */
    private fun field(label: String) = compose.onAllNodes(hasText(label) and hasSetTextAction())[0]
    private fun SemanticsNodeInteraction.tap(): SemanticsNodeInteraction {
        val scrolls = generateSequence(fetchSemanticsNode()) { it.parent }
            .any { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) }
        return (if (scrolls) performScrollTo() else this).performClick().also { compose.waitForIdle() }
    }

    private fun account() = AccountUi(
        id = "a", title = "Privat", address = "me@example.test", kind = AccountKind.IMAP, presetId = "custom",
        color = 0xFF3B82F6.toInt(), user = "me@example.test",
        incoming = ServerDraft("imap.example.test", 993, MailSecurity.TLS), smtp = null, pop3Rule = Pop3Rule(),
        appPassword = false, mode = SyncMode.INSTANT, minutesNow = null, slower = null, needsLogin = false,
        loginSince = null, fetching = false, failing = false,
    )

    private fun top(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().top
    private fun left(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().left

    private fun fillAccess() {
        field("E-Mail-Adresse").performTextInput("me@example.test")
        field("Passwort").performTextInput("secret")
    }

    @Test
    fun welcomeOnlyWithoutAccounts() {
        draw()
        text("Willkommen bei Prudii Mail").assertIsDisplayed()
        text("Deine E-Mails bleiben auf deinem Gerät. Kein Tracking, keine Cloud.").assertIsDisplayed()
        button("Konto hinzufügen").tap()
        text("Wähle deinen Anbieter").assertIsDisplayed()
        text("Willkommen bei Prudii Mail").assertDoesNotExist()

        host.list.value = listOf(account())
        draw()
        text("Willkommen bei Prudii Mail").assertDoesNotExist()
        text("Wähle deinen Anbieter").assertIsDisplayed()
    }

    @Test
    fun sixProvidersAndManual() {
        host.list.value = listOf(account())
        draw()
        val names = ProviderPresets.all.map { it.name }
        assertEquals(listOf("Google", "Microsoft", "Apple", "GMX", "WEB.DE", "Fastmail"), names)
        val tops = (names + "Manuell konfigurieren").map { top(button(it)) }
        assertEquals(tops.sorted(), tops)
        assertEquals(7, tops.toSet().size)
        text("Proton").assertDoesNotExist()
        text("Schritt 1 von 3").assertDoesNotExist()
        compose.onNode(hasContentDescription("Schritt 1 von 3")).assertExists()
        button("Fastmail").tap()
        compose.onNode(hasContentDescription("Schritt 2 von 3")).assertExists()
    }

    @Test
    fun googleWithoutPlay() {
        host.list.value = listOf(account())
        host.google = false
        draw()
        button("Google").tap()
        text("Anmelden").assertIsDisplayed()
        compose.onNode(hasText("App-Passwort", substring = true) and !hasClickAction()).assertExists()
        field("Passwort").assertExists()
        button("Verbinden").assertExists()
        button("Mit Google anmelden").assertDoesNotExist()
        assertTrue(model.state.value.form.appPassword)
        // The link to the provider's page for app passwords.
        button("App-Passwort erstellen").assertExists()
    }

    @Test
    fun googleWithPlay() {
        host.list.value = listOf(account())
        draw()
        button("Google").tap()
        button("Mit Google anmelden").assertIsDisplayed()
        val link = button("Stattdessen App-Passwort verwenden")
        assertTrue(top(link) > top(button("Mit Google anmelden")))
        link.tap()
        field("Passwort").assertExists()
        button("Verbinden").assertExists()
        assertEquals(SetupPage.SIGN_IN, model.state.value.page)
    }

    @Test
    fun appPasswordHintAndLink() {
        host.list.value = listOf(account())
        draw()
        button("Fastmail").tap()
        compose.onNode(hasText("App-Passwort", substring = true) and !hasClickAction()).assertExists()
        button("App-Passwort erstellen").assertExists()
        field("Passwort").performTextInput("ab cd\n")
        assertEquals("ab cd\n", model.state.value.password)
    }

    @Test
    fun manualImap() {
        host.list.value = listOf(account())
        draw()
        button("Manuell konfigurieren").tap()
        text("Manuell konfigurieren").assertIsDisplayed()
        button("IMAP").assertExists()
        button("POP3").assertExists()
        field("E-Mail-Adresse").assertExists()
        field("Passwort").assertExists()
        text("Manche Anbieter verlangen ein App-Passwort.").assertExists()
        field("Anzeigename").assertExists()
        text("Kontofarbe").assertExists()
        compose.onNode(hasContentDescription("Schritt 2 von 3")).assertExists()
        button("Verbinden").assertDoesNotExist()
        fillAccess()
        button("Weiter").tap()

        text("Server eintragen").assertIsDisplayed()
        text("Eingang, IMAP").assertExists()
        text("Ausgang, SMTP").assertExists()
        text("IMAP läuft immer verschlüsselt über SSL/TLS.").assertExists()
        text("POP3 lädt nur den Posteingang. Gesendete Mails und andere Ordner bleiben auf dem Server.").assertDoesNotExist()
        // The user name follows the address.
        assertEquals("me@example.test", model.state.value.form.user)
        button("Verbinden").tap()
        assertEquals(SetupPage.SERVERS, model.state.value.page)
        assertTrue(SetupField.HOST in model.state.value.errors)
    }

    @Test
    fun manualPop3() {
        host.list.value = listOf(account())
        draw()
        button("Manuell konfigurieren").tap()
        button("POP3").tap()
        fillAccess()
        button("Weiter").tap()

        text("Eingang, POP3").assertExists()
        text("POP3 lädt nur den Posteingang. Gesendete Mails und andere Ordner bleiben auf dem Server.").assertExists()
        text("IMAP läuft immer verschlüsselt über SSL/TLS.").assertDoesNotExist()
        assertEquals("995", model.state.value.form.port)
        field("Server").performTextInput("pop.example.test")
        button("Weiter").tap()
        assertEquals(SetupPage.POP3_RULE, model.state.value.page)
        text("Mails auf dem Server").assertExists()
        button(KEEP).assertExists()
        button("Weiter").assertExists()
    }

    private fun toRulePage() {
        host.list.value = listOf(account())
        draw()
        model.choose("custom")
        model.setKind(AccountKind.POP3)
        model.setAddress("me@example.test")
        model.setPassword("secret")
        model.setHost("pop.example.test")
        model.next()
        model.next()
        assertEquals(SetupPage.POP3_RULE, model.state.value.page)
        compose.waitForIdle()
    }

    @Test
    fun pop3WarningVisible() {
        toRulePage()
        for (size in SIZES) {
            for (scale in listOf(1f, 2f)) {
                redraw(size, scale)
                val label = "$size $scale"
                text(WARNING).assertDoesNotExist()
                button(AFTER_FETCH).tap()
                compose.onNode(hasText(WARNING, substring = true)).performScrollTo().assertIsDisplayed()
                button(KEEP).tap()
                compose.onNode(hasText(WARNING, substring = true)).assertDoesNotExist()
                model.setKeep(Pop3Keep.AFTER_DAYS)
                compose.waitForIdle()
                compose.onNode(hasText(WARNING, substring = true)).performScrollTo().assertIsDisplayed()
                val box = compose.onNode(hasText(WARNING, substring = true)).getUnclippedBoundsInRoot()
                val root = compose.onRoot().getUnclippedBoundsInRoot()
                assertTrue(label, box.left >= root.left && box.right <= root.right)
                button("Weiter").assertIsDisplayed()
                model.setKeep(Pop3Keep.KEEP)
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun errorAtField() {
        host.list.value = listOf(account())
        draw()
        button("GMX").tap()
        fillAccess()
        host.result = SetupResult.Refused(ServerPart.INCOMING, ServerReply.of("Authentication failed"))
        button("Verbinden").tap()

        val banner = text("Anmeldung fehlgeschlagen")
        banner.assertIsDisplayed()
        text("Der Server hat die Anmeldung abgelehnt. Prüfe E-Mail-Adresse und Passwort.").assertExists()
        text("Antwort des Servers: Authentication failed").assertExists()
        assertTrue(top(banner) < top(field("E-Mail-Adresse")))
        val password = field("Passwort").fetchSemanticsNode().config
        assertTrue("marked for TalkBack", password.getOrNull(SemanticsProperties.Error) != null)
        button("Erneut versuchen").assertIsDisplayed()

        // Typing clears the mark of that field.
        field("Passwort").performTextInput("x")
        assertTrue(field("Passwort").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error) == null)
    }

    @Test
    fun errorAtServerField() {
        host.list.value = listOf(account())
        draw()
        model.choose("custom")
        model.setAddress("me@example.test")
        model.setPassword("secret")
        model.setHost("imap.werkstat.example.test")
        model.next()
        host.result = SetupResult.Trouble(ServerPart.INCOMING, CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND))
        model.next()
        compose.waitForIdle()
        text("Server nicht gefunden").assertIsDisplayed()
        text("Die Serveradresse konnte nicht aufgelöst werden.").assertExists()
        text("Überprüfe den Hostnamen auf Tippfehler.").assertExists()
        assertTrue(field("Server").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error) != null)
        button("Erneut versuchen").assertIsDisplayed()
    }

    @Test
    fun offlineIsNotNotFound() {
        host.list.value = listOf(account())
        draw()
        button("GMX").tap()
        fillAccess()
        host.result = SetupResult.Offline
        button("Verbinden").tap()
        text("Keine Internetverbindung").assertIsDisplayed()
        text("Server nicht gefunden").assertDoesNotExist()
    }

    private fun hasScrollParent(node: SemanticsNode): Boolean =
        generateSequence(node) { it.parent }.any { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }

    @Test
    fun widths() {
        host.list.value = listOf(account())
        for (size in SIZES) {
            for (scale in listOf(1f, 2f)) {
                val label = "$size $scale"
                draw(size, scale)
                button("Manuell konfigurieren").assertIsDisplayed()
                button("Manuell konfigurieren").tap()
                val next = if (size == ACROSS) "Verbinden" else "Weiter"
                // The main button stays in view, below the scrolling part, so that the keyboard cannot cover it.
                button(next).assertIsDisplayed()
                assertFalse(label, hasScrollParent(button(next).fetchSemanticsNode()))
                val width = field("E-Mail-Adresse").getUnclippedBoundsInRoot()
                assertTrue("$label $width", width.right - width.left <= 560.dp)
                if (size == ACROSS) {
                    text("Eingang, IMAP").assertIsDisplayed()
                    assertTrue(label, left(field("Server")) > left(field("E-Mail-Adresse")) + 200.dp)
                    assertTrue(label, top(text("Eingang, IMAP")) < top(field("Passwort")) + 200.dp)
                } else {
                    text("Eingang, IMAP").assertDoesNotExist()
                }
            }
        }
    }

    @Test
    fun wideManualWayConnectsFromOnePage() {
        host.list.value = listOf(account())
        draw(ACROSS)
        button("Manuell konfigurieren").tap()
        fillAccess()
        button("Verbinden").tap()
        assertEquals(setOf(SetupField.HOST), model.state.value.errors)
        field("Server").performTextInput("imap.example.test")
        button("Verbinden").tap()
        assertEquals(1, host.adds.size)
        assertEquals(SetupPage.FETCH, model.state.value.page)
    }
}
