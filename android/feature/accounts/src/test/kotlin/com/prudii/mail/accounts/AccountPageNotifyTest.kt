package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The rows "Jetzt abrufen" (last fetch) and "Benachrichtigungen" (switch, or why it is none) of the account page. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountPageNotifyTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private var notificationsOpened = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun open(account: AccountUi) {
        host.list.value = listOf(account)
        RuntimeEnvironment.setQualifiers("+de-w400dp-h800dp-port")
        compose.activityRule.scenario.recreate()
        val model = AccountsViewModel(host, SavedStateHandle())
        model.open(account.id)
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme { AccountsRoute(model, onClose = {}, onWelcome = {}, onNotifications = { notificationsOpened++ }) }
            }
        }
        compose.waitForIdle()
    }

    private fun row(title: String) = compose.onNode(hasText(title) and hasClickAction()).also { it.performScrollTo() }

    private fun isSwitch() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    @Test
    fun theFetchRowNamesTheLastFetch() {
        open(accountUi("a").copy(lastRunAt = System.currentTimeMillis() - 2 * 60 * 60 * 1000L))
        row("Jetzt abrufen")
        compose.onNode(hasText("Letzter Abruf:", substring = true)).assertExists()
    }

    @Test
    fun theFetchRowSaysSoWhenNothingWasFetchedYet() {
        open(accountUi("a").copy(lastRunAt = null))
        compose.onNode(hasText("Noch nicht abgerufen")).assertExists()
    }

    @Test
    fun tappingTheFetchRowFetchesOnce() {
        open(accountUi("a"))
        row("Jetzt abrufen").performClick()
        assertEquals(listOf("a"), host.fetches)
    }

    @Test
    fun whileFetchingTheRowShowsItAndNotTheLastFetch() {
        open(accountUi("a").copy(fetching = true, lastRunAt = System.currentTimeMillis()))
        compose.onNode(hasText("Wird abgerufen …")).assertExists()
        compose.onNode(hasText("Letzter Abruf:", substring = true)).assertDoesNotExist()
    }

    @Test
    fun notificationsOnIsASwitchThatIsOn() {
        open(accountUi("a").copy(notify = NotifyUi.ON))
        compose.onNode(hasText("Benachrichtigungen") and isSwitch()).performScrollTo().assertIsOn()
    }

    @Test
    fun notificationsOffIsASwitchThatIsOff() {
        open(accountUi("a").copy(notify = NotifyUi.OFF))
        compose.onNode(hasText("Benachrichtigungen") and isSwitch()).performScrollTo().assertIsOff()
    }

    @Test
    fun theSwitchTellsTheHostAndFollowsIt() {
        open(accountUi("a").copy(notify = NotifyUi.ON))
        val switch = compose.onNode(hasText("Benachrichtigungen") and isSwitch()).performScrollTo()
        switch.performClick()
        assertEquals(listOf("a" to false), host.notifies)
        compose.waitForIdle()
        switch.assertIsOff()
        switch.performClick()
        assertEquals(listOf("a" to false, "a" to true), host.notifies)
        compose.waitForIdle()
        switch.assertIsOn()
    }

    @Test
    fun whenAllNotificationsAreOffTheRowGivesTheReasonAndOpensTheNotificationsPage() {
        open(accountUi("a").copy(notify = NotifyUi.ALL_OFF))
        compose.onNode(hasText("Alle Benachrichtigungen sind aus")).assertExists()
        compose.onNode(hasText("Benachrichtigungen") and isSwitch()).assertDoesNotExist()
        row("Benachrichtigungen").performClick()
        assertEquals(1, notificationsOpened)
        assertEquals(emptyList<Pair<String, Boolean>>(), host.notifies)
    }

    @Test
    fun whenAndroidBlocksThemTheRowGivesTheReasonAndOpensTheNotificationsPage() {
        open(accountUi("a").copy(notify = NotifyUi.BLOCKED))
        compose.onNode(hasText("In Android ausgeschaltet")).assertExists()
        compose.onNode(hasText("Benachrichtigungen") and isSwitch()).assertDoesNotExist()
        row("Benachrichtigungen").performClick()
        assertEquals(1, notificationsOpened)
        assertEquals(emptyList<Pair<String, Boolean>>(), host.notifies)
    }
}
