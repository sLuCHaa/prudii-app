package com.prudii.mail.accounts

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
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
import org.junit.Test

internal fun accountUi(
    id: String = "a",
    title: String = "Privat",
    kind: AccountKind = AccountKind.IMAP,
    appPassword: Boolean = false,
    mode: SyncMode = SyncMode.INSTANT,
    rule: Pop3Rule = Pop3Rule(),
    smtp: ServerDraft? = null,
    needsLogin: Boolean = false,
    failing: Boolean = false,
) = AccountUi(
    id = id, title = title, address = "$id@example.test", kind = kind, presetId = "custom",
    color = ACCOUNT_COLORS.first(), user = "$id@example.test",
    incoming = ServerDraft("imap.example.test", 993, MailSecurity.TLS), smtp = smtp, pop3Rule = rule,
    appPassword = appPassword, mode = mode, minutesNow = null, slower = null, needsLogin = needsLogin,
    loginSince = null, fetching = false, failing = failing,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AccountsViewModelTest {
    private val host = FakeAccountsHost()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(accountUi("a", "Privat"), accountUi("b", "Arbeit", AccountKind.POP3))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun model(saved: SavedStateHandle = SavedStateHandle()) = AccountsViewModel(host, saved)

    @Test
    fun nameAndColor() {
        val m = model()
        m.open("a")
        m.setName("Zuhause")
        m.setColor(ACCOUNT_COLORS[3])
        assertEquals("Zuhause", host.list.value.first().title)
        assertEquals(ACCOUNT_COLORS[3], host.list.value.first().color)
        // Empty: the address.
        m.setName("  ")
        assertEquals("a@example.test", host.list.value.first().title)
        assertEquals("a@example.test", m.current.value?.title)
        // Too long, and a line break: cut and cleaned.
        m.setName("x".repeat(80) + "\n")
        assertEquals(60, m.state.value.name.length)
        assertEquals(60, host.looks.last().second.length)
        // Two accounts with the same name break nothing.
        m.open("b")
        m.setName("Zuhause")
        assertEquals(listOf("x".repeat(60), "Zuhause"), host.list.value.map { it.title })
        assertEquals(ACCOUNT_COLORS.first(), host.list.value[1].color)
    }

    @Test
    fun removeAskSaysSoWhenTheCountFails() {
        host.unsentFails = true
        val m = model()
        m.open("a")
        m.askRemove()
        assertEquals(RemoveAsk.UNKNOWN, m.state.value.removeAsk!!.unsent)
    }

    @Test
    fun removeAsks() {
        host.waiting["a"] = 3
        host.unsent["a"] = 2
        val m = model()
        m.open("a")
        m.askRemove()
        val ask = m.state.value.removeAsk!!
        assertEquals("Privat", ask.title)
        assertEquals(3, ask.waiting)
        assertEquals(2, ask.unsent)
        assertEquals(AccountKind.IMAP, ask.kind)
        // Nothing is gone before the answer.
        assertTrue(host.removed.isEmpty())
        m.cancelRemove()
        assertNull(m.state.value.removeAsk)
        assertTrue(host.removed.isEmpty())
        m.askRemove()
        m.confirmRemove()
        assertEquals(listOf("a"), host.removed)
        assertEquals(listOf("b"), host.list.value.map { it.id })
        assertEquals(AccountsPage.LIST, m.state.value.page)
        assertFalse(m.state.value.noAccounts)
    }

    @Test
    fun removeLast() {
        host.list.value = listOf(accountUi("a"))
        val m = model()
        m.open("a")
        m.askRemove()
        m.confirmRemove()
        assertTrue(m.state.value.noAccounts)
        m.welcomeShown()
        assertFalse(m.state.value.noAccounts)
    }

    @Test
    fun removeWhileFetching() {
        host.list.value = host.list.value.map { it.copy(fetching = true) }
        val m = model()
        m.open("a")
        m.askRemove()
        m.confirmRemove()
        // The host ends the fetch; the others are untouched.
        assertEquals(listOf("a"), host.removed)
        assertEquals(listOf("b"), host.list.value.map { it.id })
        assertTrue(host.fetches.isEmpty())
    }

    @Test
    fun ruleSharper() {
        host.list.value = listOf(accountUi("b", "Verein", AccountKind.POP3))
        val m = model()
        m.open("b")
        m.openRule()
        assertFalse(m.ruleSharper())
        m.setRule(Pop3Rule(Pop3Keep.AFTER_FETCH))
        // The warning stands before anything is saved.
        assertTrue(m.ruleSharper())
        assertTrue(host.rules.isEmpty())
        m.saveRule()
        assertEquals(listOf("b" to Pop3Rule(Pop3Keep.AFTER_FETCH)), host.rules)
        assertEquals(AccountsPage.ACCOUNT, m.state.value.page)
        // A wrong number of days is not saved.
        m.openRule()
        m.setRule(Pop3Rule(Pop3Keep.AFTER_DAYS))
        m.setDays("0")
        m.saveRule()
        assertEquals(1, host.rules.size)
    }

    @Test
    fun accountVanishes() {
        val m = model()
        m.open("a")
        m.openFetch()
        host.list.value = host.list.value.filterNot { it.id == "a" }
        assertEquals(AccountsPage.LIST, m.state.value.page)
        assertNull(m.state.value.id)
        assertNull(m.current.value)
        // Back from the list closes.
        assertFalse(m.back())
    }

    @Test
    fun backWalksUp() {
        val m = model()
        m.open("b")
        m.openRule()
        assertTrue(m.back())
        assertEquals(AccountsPage.ACCOUNT, m.state.value.page)
        assertTrue(m.back())
        assertEquals(AccountsPage.LIST, m.state.value.page)
        assertFalse(m.back())
    }

    @Test
    fun survivesTurn() {
        val saved = SavedStateHandle()
        model(saved).apply { open("b"); openRule() }
        val again = model(saved)
        assertEquals("b", again.state.value.id)
        assertEquals(AccountsPage.POP3_RULE, again.state.value.page)
    }

    @Test
    fun fetchAndMode() {
        val m = model()
        m.open("a")
        m.fetchNow()
        m.setMode(SyncMode.EVERY_30)
        assertEquals(listOf("a"), host.fetches)
        assertEquals(listOf("a" to SyncMode.EVERY_30), host.modes)
    }

    @Test
    fun everyEntryLeavesFromItsPageAlsoAfterARestart() {
        for (entry in AccountEntry.entries) {
            val saved = SavedStateHandle()
            AccountsViewModel(host, saved, "a", entry)
            val m = AccountsViewModel(host, saved, "a", entry)
            assertEquals(entry.page, m.state.value.page)
            assertEquals("$entry", false, m.back())
        }
    }

    @Test
    fun anAccountOpenedAloneHasNoList() {
        val m = AccountsViewModel(host, SavedStateHandle(), "a", AccountEntry.ACCOUNT)
        m.openFetch()
        m.toStart()
        assertEquals(AccountsPage.ACCOUNT, m.state.value.page)
        assertEquals(false, m.back())
        host.list.value = host.list.value.filterNot { it.id == "a" }
        assertEquals(true, m.state.value.gone)
        assertEquals(true, AccountsViewModel(host, SavedStateHandle(), "unknown").state.value.gone)
    }

    @Test
    fun theNameStaysWhenTheColourChangesAfterARestoreOrSigningInAgain() {
        // Restored on a sub page: the name field is empty until the account page shows again.
        val saved = SavedStateHandle()
        model(saved).apply { open("a"); openSignature() }
        val restored = model(saved)
        assertEquals(AccountsPage.SIGNATURE, restored.state.value.page)
        assertTrue(restored.back())
        assertEquals("Privat", restored.state.value.name)
        restored.setColor(ACCOUNT_COLORS[2])
        assertEquals("Privat", host.looks.last().second)
        // Signed in again: the same.
        val m = model()
        m.open("a")
        m.openSignAgain()
        m.back()
        m.setColor(ACCOUNT_COLORS[4])
        assertEquals("Privat", host.looks.last().second)
        assertEquals("Privat", host.list.value.first().title)
    }

    @Test
    fun aTypedPasswordIsGoneWhenTheSignInAgainPageLeavesTheScreen() {
        val m = AccountsViewModel(host, SavedStateHandle(), "a", AccountEntry.SIGN_IN)
        assertEquals(AccountsPage.SIGN_AGAIN, m.state.value.page)
        m.setPassword("x".repeat(6))
        assertEquals(false, m.back())
        assertEquals("", m.state.value.password)
        assertNull(m.state.value.consent)
    }
}
