package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private val SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1280dp-h800dp-land")

internal class NoSettings : DeviceSettings {
    var battery = 0
    var notifications = 0
    var sleep = 0

    override fun askForBattery() = true.also { battery++ }

    override fun openSleepSettings() = true.also { sleep++ }

    override fun openNotificationSettings() = true.also { notifications++ }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountsPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private val settings = NoSettings()
    private lateinit var model: AccountsViewModel
    private var welcome = 0
    private var added = 0
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(
            accountUi("imap", "Privat"),
            accountUi("gmail", "Google", AccountKind.GMAIL),
            accountUi("gapp", "Gmail App", AccountKind.GMAIL, appPassword = true),
            accountUi("out", "Outlook", AccountKind.OUTLOOK),
            accountUi("pop", "Verein", AccountKind.POP3),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun draw(size: String = SIZES.first(), fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers("+$size")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    AccountsRoute(
                        shown, settings, onAdd = { added++ }, onClose = { closed++ }, onWelcome = { welcome++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun open(id: String, size: String = SIZES.first(), scale: Float = 1f) {
        model = AccountsViewModel(host, SavedStateHandle())
        model.open(id)
        draw(size, scale)
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun part(text: String) = compose.onNode(hasText(text, substring = true))
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun list() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            model = AccountsViewModel(host, SavedStateHandle())
            draw(size, scale)
            text("Privat").assertExists()
            text("Verein").assertExists()
            button("Konto hinzufügen").performScrollTo().assertIsDisplayed()
            part("Dieses Gerät").assertExists()
            part("Benachrichtigungen").assertExists()
            part("Akku").assertExists()
        }
        button("Konto hinzufügen").performClick()
        assertEquals(1, added)
    }

    @Test
    fun rowsPerKind() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            for ((id, pop3, servers) in listOf(
                Triple("imap", false, true), Triple("gmail", false, false), Triple("gapp", false, true),
                Triple("out", false, false), Triple("pop", true, true),
            )) {
                open(id, size, scale)
                part("Abruf").assertExists()
                button("Konto entfernen").performScrollTo().assertExists()
                assertEquals("$id pop3", pop3, compose.onAllNodes(hasText("Mails auf dem Server")).fetchSemanticsNodes().isNotEmpty())
                assertEquals(
                    "$id servers", servers,
                    compose.onAllNodes(hasText("Server-Einstellungen")).fetchSemanticsNodes().isNotEmpty(),
                )
            }
        }
    }

    @Test
    fun serversRowOpensServers() {
        open("imap")
        button("Server-Einstellungen").performScrollTo().performClick()
        assertEquals(AccountsPage.SERVERS, model.state.value.page)
        text("Prüfen und speichern").assertExists()
    }

    @Test
    fun removeAsks() {
        host.waiting["pop"] = 3
        for (size in SIZES) {
            open("pop", size)
            button("Konto entfernen").performScrollTo().performClick()
            text("Konto löschen?").assertIsDisplayed()
            compose.onNode(hasText("Verein") and hasAnyAncestor(isDialog())).assertExists()
            part("Die Mails dieses POP3-Kontos liegen möglicherweise nur auf diesem Gerät und gehen mit dem Konto unwiderruflich verloren.")
                .assertExists()
            part("3 Aktionen").assertExists()
            button("Abbrechen").performClick()
            assertTrue(host.removed.isEmpty())
        }
        open("pop")
        button("Konto entfernen").performScrollTo().performClick()
        button("Konto löschen").performClick()
        assertEquals(listOf("pop"), host.removed)
    }

    @Test
    fun removeShowsUnsentMails() {
        host.unsent["imap"] = 2
        host.unsent["pop"] = 1
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            open("imap", size, scale)
            button("Konto entfernen").performScrollTo().performClick()
            part("2 ungesendete Mails oder Entwürfe werden mit dem Konto gelöscht.").assertExists()
            button("Abbrechen").performClick()
        }
        host.unsentFails = true
        open("pop", SIZES[0], 2f)
        button("Konto entfernen").performScrollTo().performClick()
        part("Ungesendete Mails oder Entwürfe dieses Kontos werden möglicherweise mit ihm gelöscht.").assertExists()
    }

    @Test
    fun removeAsksImap() {
        open("imap")
        button("Konto entfernen").performScrollTo().performClick()
        compose.onNode(hasText("Privat") and hasAnyAncestor(isDialog())).assertExists()
        part("bleiben auf dem Server").assertExists()
        assertEquals(0, compose.onAllNodes(hasText("Aktion", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun removeLastGoesToWelcome() {
        host.list.value = listOf(accountUi("imap", "Privat"))
        open("imap")
        button("Konto entfernen").performScrollTo().performClick()
        button("Konto löschen").performClick()
        compose.waitForIdle()
        assertEquals(1, welcome)
    }

    @Test
    fun ruleSharper() {
        for (size in SIZES) {
            open("pop", size)
            model.openRule()
            compose.waitForIdle()
            assertEquals(0, compose.onAllNodes(hasText("Gilt auch für bereits abgerufene Mails", substring = true)).fetchSemanticsNodes().size)
            model.setRule(Pop3Rule(Pop3Keep.AFTER_FETCH))
            compose.waitForIdle()
            part("Gilt auch für bereits abgerufene Mails").assertExists()
        }
        assertTrue(host.rules.isEmpty())
        button("Speichern").performClick()
        assertEquals(1, host.rules.size)
    }

    @Test
    fun accountVanishes() {
        open("imap")
        host.list.value = host.list.value.filterNot { it.id == "imap" }
        compose.waitForIdle()
        button("Konto hinzufügen").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun deviceSection() {
        host.deviceState.value = host.deviceState.value.copy(
            notificationsAllowed = false, unrestricted = false, samsung = true, samsungDone = false,
        )
        model = AccountsViewModel(host, SavedStateHandle())
        draw()
        button("Benachrichtigungen").performScrollTo().performClick()
        assertEquals(1, settings.notifications)
        button("Akku").performScrollTo().performClick()
        assertEquals(1, settings.battery)
        part("Dauer-Anzeige").performScrollTo()
        button("Erledigt").performScrollTo().performClick()
        assertEquals(1, host.samsungDoneCalls)
    }
}
