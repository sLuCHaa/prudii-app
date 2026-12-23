package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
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
    fun unknownSavedEntriesAreDropped() {
        val saved = SavedStateHandle(mapOf("screenStack" to arrayListOf("bogus", "search")))
        assertEquals(listOf<Screen>(Screen.Search), MailNavigation(saved).stack.value)
    }
}
