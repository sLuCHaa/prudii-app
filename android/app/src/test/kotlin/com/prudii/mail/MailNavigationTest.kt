package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.settings.HomeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailNavigationTest {
    @Test
    fun stackIsSavedAndNeverEmpty() {
        val saved = SavedStateHandle()
        val nav = MailNavigation(saved)
        assertFalse(nav.pop())
        nav.push(Screen.Settings("notifications"))
        nav.push(Screen.Accounts("a"))
        nav.push(Screen.Accounts("a"))
        assertEquals(listOf(Screen.Inbox, Screen.Settings("notifications"), Screen.Accounts("a")), MailNavigation(saved).stack.value)
        assertTrue(nav.pop())
        assertEquals(Screen.Settings("notifications"), MailNavigation(saved).top)
    }

    @Test
    fun aMailOpensAboveTheSetupAndBackLeadsToIt() {
        val screens = MainViewModel(SavedStateHandle())
        screens.openSetup()
        screens.showInbox()
        assertEquals(false to false, screens.setupOpen.value to screens.accountsOpen.value)
        assertTrue(screens.back())
        assertTrue(screens.setupOpen.value)
        // The session of the setup is the same: its entries are still in the same state.
        assertEquals(1, screens.setupSession)
    }

    @Test
    fun noMailNothingToGoBackTo() {
        val screens = MainViewModel(SavedStateHandle())
        screens.showInbox()
        assertFalse(screens.back())
    }

    @Test
    fun everyWayIntoAnAccountIsSaved() {
        val saved = SavedStateHandle()
        val nav = MailNavigation(saved)
        AccountEntry.entries.forEach { nav.push(Screen.Accounts("a", it)) }
        assertEquals(AccountEntry.entries.map { Screen.Accounts("a", it) }, MailNavigation(saved).stack.value.drop(1))
        val old = SavedStateHandle(mapOf("screenStack" to arrayListOf("inbox", "accounts:", "accountsig:a", "account:")))
        assertEquals(
            listOf(Screen.Inbox, Screen.Settings(null), Screen.Accounts("a", AccountEntry.SIGNATURE)), MailNavigation(old).stack.value,
        )
    }

    private val home = Screen.Settings(null)
    private val storage = Screen.Settings("storage")
    private val import = Screen.Settings("import")
    private val account = Screen.Accounts("a", AccountEntry.ACCOUNT)

    @Test
    fun aChoiceInTheOverviewReplacesWhatIsOpen() {
        val screens = MainViewModel(SavedStateHandle())
        screens.openSettings()
        assertTrue(screens.openFromHome(storage))
        screens.openSettings("import")
        assertTrue(screens.openFromHome(account))
        assertEquals(listOf(Screen.Inbox, home, account), screens.navigation.stack.value)
        assertFalse("it is open already", screens.openFromHome(account))
        // From outside there is no overview yet: it comes below, and "back" still leads to where the user was.
        screens.closeSettings()
        screens.openOutbox()
        screens.signInAgain("a")
        screens.openFromHome(storage)
        assertEquals(listOf(Screen.Inbox, Screen.Outbox, home, storage), screens.navigation.stack.value)
        screens.backBesideHome()
        assertEquals(listOf(Screen.Inbox, Screen.Outbox), screens.navigation.stack.value)
    }

    @Test
    fun openUpdatesLeadsToThePageUpdates() {
        val screens = MainViewModel(SavedStateHandle())
        screens.openUpdates()
        assertEquals(Screen.Settings("updates"), screens.navigation.top)
    }

    @Test
    fun backBesideTheOverviewGoesPageByPage() {
        assertEquals(listOf(home, storage), backInRun(listOf(home, storage, import)))
        assertEquals(emptyList<Screen>(), backInRun(listOf(home, storage)))
        assertEquals(emptyList<Screen>(), backInRun(listOf(home)))
        assertEquals(1, runStart(listOf(Screen.Inbox, home, account)))
        assertEquals(null, runStart(listOf(Screen.Inbox, home, Screen.Setup)))
        assertEquals(HomeChoice.Page("storage"), chosenIn(listOf(home, storage, import)))
        assertEquals(HomeChoice.Page("inbox"), chosenIn(listOf(home)))
        assertEquals(HomeChoice.Account("a"), chosenIn(listOf(home, account, Screen.Settings("notifications"))))
    }

    @Test
    fun anAccountBelowAnotherKeepsItsState() {
        val screens = MainViewModel(SavedStateHandle())
        screens.openSettings()
        screens.openFromHome(account)
        val key = screens.accountsKey(account)
        screens.signInAgain("b")
        assertEquals(account, screens.navigation.stack.value[2])
        assertEquals(key, screens.accountsKey(account))
        screens.accountGone(account)
        assertEquals(listOf(Screen.Inbox, home, Screen.Accounts("b")), screens.navigation.stack.value)
    }

    @Test
    fun unknownSavedEntriesAreDropped() {
        val saved = SavedStateHandle(mapOf("screenStack" to arrayListOf("bogus", "search")))
        assertEquals(listOf<Screen>(Screen.Search), MailNavigation(saved).stack.value)
    }
}
