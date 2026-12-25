package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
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

/** The account page and its fetch page as cards (the settings design). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountCardsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private lateinit var model: AccountsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(
            accountUi("imap", "Privat"),
            accountUi("pop", "Verein", AccountKind.POP3, mode = SyncMode.EVERY_15),
            accountUi("manual", "Von Hand", mode = SyncMode.MANUAL),
            accountUi("bad", "Büro", needsLogin = true),
            accountUi("fail", "Werkstatt", failing = true),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun open(id: String, size: String = "de-w400dp-h800dp-port", fetch: Boolean = false) {
        RuntimeEnvironment.setQualifiers("+$size")
        compose.activityRule.scenario.recreate()
        model = AccountsViewModel(host, SavedStateHandle())
        model.open(id)
        if (fetch) model.openFetch()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { AccountsRoute(shown, onClose = {}, onWelcome = {}) } }
        }
        compose.waitForIdle()
    }

    private fun part(text: String) = compose.onNode(hasText(text, substring = true))
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun count(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    @Test
    fun headShowsAddressAndKind() {
        open("pop")
        part("pop@example.test · POP3").assertExists()
    }

    @Test
    fun problemsAskForTheRightThing() {
        open("bad")
        part("Anmeldung nötig").assertIsDisplayed()
        button("Neu anmelden").performClick()
        assertEquals(AccountsPage.SIGN_AGAIN, model.state.value.page)
        open("fail")
        part("Letzter Abruf fehlgeschlagen").assertIsDisplayed()
        button("Jetzt versuchen").performClick()
        assertEquals(listOf("fail"), host.fetches)
    }

    @Test
    fun noProblemNoNote() {
        open("imap")
        assertEquals(0, count("Anmeldung nötig"))
        assertEquals(0, count("Jetzt versuchen"))
    }

    @Test
    fun fetchNowIsARow() {
        open("imap")
        button("Jetzt abrufen").performClick()
        assertEquals(listOf("imap"), host.fetches)
    }

    @Test
    fun serverSectionHoldsTheRuleWithItsValue() {
        open("pop")
        part("Auf dem Server lassen").performScrollTo().assertExists()
        button("Mails auf dem Server").performScrollTo().performClick()
        assertEquals(AccountsPage.POP3_RULE, model.state.value.page)
    }

    @Test
    fun colourIsPickedByName() {
        open("imap")
        compose.onNodeWithContentDescription("Farbe 2 von 10").performScrollTo().performClick()
        assertEquals(com.prudii.mail.data.db.ACCOUNT_COLORS[1], host.looks.last().third)
    }

    @Test
    fun fetchPageOffersTheWaysAndTheSteps() {
        open("imap", fetch = true)
        part("Sofort").assertIsDisplayed()
        part("In Abständen").assertIsDisplayed()
        part("Von Hand").assertIsDisplayed()
        // Steps are only there once "at intervals" is chosen.
        assertEquals(0, count("30 Minuten"))
        button("In Abständen").performClick()
        assertEquals(listOf("imap" to SyncMode.EVERY_15), host.modes)
        host.list.value = host.list.value.map { if (it.id == "imap") it.copy(mode = SyncMode.EVERY_15) else it }
        compose.waitForIdle()
        for (minutes in listOf(5, 15, 30, 60)) compose.onNode(hasText("$minutes Minuten")).assertExists()
        compose.onNode(hasText("30 Minuten")).performClick()
        assertEquals("imap" to SyncMode.EVERY_30, host.modes.last())
    }

    @Test
    fun pop3HasNoInstantAndSaysSo() {
        open("pop", fetch = true)
        assertEquals(0, count("Neue Mails kommen, sobald"))
        part("POP3 kennt kein Sofort").assertIsDisplayed()
        part("Vorschlag für dieses Konto: 5 Minuten").assertExists()
    }

    @Test
    fun wifiOnlyIsNotOfferedByHand() {
        open("imap", fetch = true)
        part("Nur im WLAN").assertIsDisplayed()
        open("manual", fetch = true)
        assertEquals(0, count("Nur im WLAN"))
    }

    @Test
    fun wifiOnlySwitches() {
        open("imap", fetch = true)
        button("Nur im WLAN").performClick()
        assertEquals(mapOf("imap" to true), host.wifiOnly)
    }

    @Test
    fun wideShowsTheFetchOpenAndNoRowForIt() {
        open("imap", "de-w1280dp-h800dp-land")
        part("In Abständen").assertIsDisplayed()
        assertTrue(count("Sofort") > 0)
        button("Jetzt abrufen").performClick()
        assertEquals(listOf("imap"), host.fetches)
        assertEquals(AccountsPage.ACCOUNT, model.state.value.page)
    }
}
