package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.account.FetchOutcome
import android.net.ConnectivityManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.account.ServerSettings
import kotlinx.coroutines.CoroutineScope
import com.prudii.mail.inbox.UpdateOffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import com.prudii.mail.settings.SettingsPages
import org.junit.Assert.assertFalse
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager

private val COUNTED = ServerSettings(AccountKind.POP3, "pop.example.org", 995, MailSecurity.TLS, "bert")

/** The network goes at the very moment somebody starts to follow it. */
@Implements(ConnectivityManager::class)
class LosingNetwork : ShadowConnectivityManager() {
    @Implementation
    override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback) {
        super.registerDefaultNetworkCallback(networkCallback)
        networkCallback.onLost(activeNetwork!!)
    }
}

internal class RecordedTargets : AccountTargets {
    val seen = mutableListOf<String>()

    override fun openOutbox() {}

    override fun openDrafts() {}
    override fun openSettings() {}

    override fun openUpdates() {
        seen += "updates"
    }

    override fun openAccounts() {
        seen += "list"
    }

    override fun signInAgain(accountId: String) {
        seen += "sign:$accountId"
    }

    override fun fixPause() {
        seen += "device"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class InboxBridgeTest : ProtoTestBase() {
    private val online = MutableStateFlow(true)
    private val targets = RecordedTargets()
    private val bridge by lazy { InboxBridge(sync, online, CoroutineScope(Dispatchers.Unconfined), targets) }

    private fun now() = runBlocking { bridge.states.first() }

    /** Waits in real time, up to ten seconds, until the condition holds; the final assertions then say what is wrong. */
    private suspend fun eventually(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeoutOrNull(10_000) { while (!condition()) delay(10) }
    }

    @Test
    fun aFetchedAccountHasNoTrouble() {
        assertTrue(now().known.isEmpty())
        addAccount("a")
        val state = now()
        assertEquals(setOf("a"), state.known)
        assertTrue(state.online)
        assertTrue(state.fetching.isEmpty() && state.needsLogin.isEmpty() && state.failing.isEmpty())
        assertTrue(state.localOnly.isEmpty() && state.serverDelete.isEmpty())
        assertNull(state.pause)
        online.value = false
        // The shared flow may still replay the old state for a moment: wait for the new one.
        assertEquals(state.copy(online = false), runBlocking { bridge.states.first { !it.online } })
    }

    @Test
    fun theOfferReachesTheInboxAndLaterIsPassedOn() {
        val offers = MutableStateFlow<UpdateOffer?>(null)
        var later = 0
        val real = InboxBridge(sync, online, CoroutineScope(Dispatchers.Unconfined), targets, offers) { later++ }
        assertNull(runBlocking { real.states.first() }.update)
        offers.value = UpdateOffer("0.2.0", "Signatur")
        assertEquals(UpdateOffer("0.2.0", "Signatur"), runBlocking { real.states.first { it.update != null } }.update)
        real.laterUpdate()
        assertEquals(1, later)
    }

    @Test
    fun theUpdateNoteOpensTheUpdatesPage() {
        bridge.openUpdates()
        assertEquals(listOf("updates"), targets.seen)
    }

    @Test
    fun aRefusedLoginTellsSinceWhen() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        assertEquals(mapOf("a" to app.now), now().needsLogin)
        bridge.signInAgain("a")
        assertEquals(listOf("sign:a"), targets.seen)
    }

    @Test
    fun failingAccountsAreNamed() {
        addAccount("p", COUNTED)
        app.imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        addAccount("a")
        assertEquals(setOf("a"), now().failing)
        assertTrue(account("a").outcome is FetchOutcome.Failed)
    }

    @Test
    fun onlyPop3AccountsAreLocalOnly() {
        addAccount("a")
        addAccount("p", COUNTED)
        addAccount("q", COUNTED.copy(pop3Rule = Pop3Rule(withLocal = true)))
        addAccount("o", ServerSettings(AccountKind.OUTLOOK, "graph.example.org", 443, MailSecurity.TLS, "me", loginId = "login"))
        val state = now()
        assertEquals(setOf("p", "q"), state.localOnly)
        assertEquals("POP3 with the rule to delete on the server too", setOf("q"), state.serverDelete)
    }

    @Test
    fun aPauseIsHandledOnTheAccountScreen() {
        addAccount("a")
        val from = app.now
        pass(61)
        sync.returnedToApp()
        assertEquals(from..app.now, now().pause)
        bridge.fixPause()
        assertEquals(listOf("device"), targets.seen)
        sync.samsungStepDone()
        assertNull(now().pause)
    }

    @Test
    fun threeWaysIn() {
        addAccount("a")
        val screens = MainViewModel(SavedStateHandle())
        val real = InboxBridge(sync, online, CoroutineScope(Dispatchers.Unconfined), screens)
        // The list of accounts is gone: the sidebar and the note open the overview, the banner the page of notifications.
        real.openAccounts()
        assertEquals(Screen.Settings(null), screens.shown.value)
        screens.closeSettings()
        real.signInAgain("a")
        assertEquals(true to "a", screens.accountsOpen.value to screens.signAgainOf.value)
        screens.closeAccounts()
        assertEquals(false, screens.accountsOpen.value)
        real.fixPause()
        assertEquals(Screen.Settings(SettingsPages.NOTIFICATIONS), screens.shown.value)
        // The notification and the app name the same target.
        val restored = MainViewModel(SavedStateHandle())
        restored.signInAgain("a")
        assertEquals("a", restored.signAgainOf.value)
    }

    @Test
    fun theBridgePassesOnTheFirstFetchesAndTheRetry() {
        assertEquals(runBlocking { sync.firstFetches.first() }, runBlocking { bridge.firstFetches.first() })
        addAccount("a")
        val before = app.imap.configs.size
        bridge.fetch("a")
        assertTrue(app.imap.configs.size > before)
    }

    @Test
    fun fetchAllFetchesEveryAccount() {
        addAccount("a")
        addAccount("p", COUNTED)
        val before = app.imap.configs.size to app.pop3.configs.size
        bridge.fetchAll()
        assertTrue(app.imap.configs.size > before.first)
        assertTrue(app.pop3.configs.size > before.second)
    }

    @Test
    fun theNetworkIsFollowed() = runTest(UnconfinedTestDispatcher()) {
        val network = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        // The app itself listens too, and the set has no order: take the one that is new.
        val before = network.networkCallbacks.toSet()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { onlineStates(app).collect { seen += it } }
        assertEquals(listOf(true), seen)
        val callback = (network.networkCallbacks - before).single()
        val active = app.getSystemService(ConnectivityManager::class.java).activeNetwork!!
        callback.onLost(active)
        callback.onAvailable(active)
        assertEquals(listOf(true, false, true), seen)
    }

    @Test
    @Config(shadows = [LosingNetwork::class])
    fun aNetworkLostAtTheStartIsNotOverwritten() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { onlineStates(app).collect { seen += it } }
        assertEquals(listOf(true, false), seen)
    }

    @Test
    fun allWatchTheSameStates() = runTest(UnconfinedTestDispatcher()) {
        var watched = 0
        var ended = 0
        val counted = flow {
            watched++
            try {
                emitAll(online)
            } finally {
                ended++
            }
        }
        val bridge = InboxBridge(sync, counted, CoroutineScope(Dispatchers.Unconfined), RecordedTargets())
        val seen = List(2) { CopyOnWriteArrayList<Boolean>() }
        val watchers = seen.map { states -> launch { bridge.states.collect { states += it.online } } }
        // The counts come from the database on another thread, so the states arrive a moment later.
        eventually { seen.all { it == listOf(true) } }
        online.value = false
        eventually { seen.all { it == listOf(true, false) } }
        assertEquals(listOf(listOf(true, false), listOf(true, false)), seen)
        assertEquals(1 to 0, watched to ended)
        watchers.forEach { it.cancel() }
        eventually { ended == 1 }
        assertEquals("nobody looks any more", 1 to 1, watched to ended)
        online.value = true
        // The old state is dropped on another thread just after the last watcher left: wait for the new one.
        val again = withContext(Dispatchers.Default) { withTimeoutOrNull(10_000) { bridge.states.first { it.online } } }
        assertTrue("nothing old", again?.online == true)
    }

    @Test
    fun arrangedFoldersKeepThePlacesOfTheOthers() {
        addAccount("a")
        assertFalse(now().accountsArranged)
        // Without an archive on the screen.
        bridge.setFolderOrder(listOf(FolderRole.TRASH, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.SPAM))
        assertEquals(
            listOf(FolderRole.TRASH, FolderRole.SENT, FolderRole.ARCHIVE, FolderRole.DRAFTS, FolderRole.SPAM, FolderRole.IMPORTANT, FolderRole.ALL),
            sync.settings.folderOrder,
        )
        bridge.setOwnFolders("a", listOf("x", "y", "z"))
        bridge.setOwnFolders("a", listOf("z", "x"))
        assertEquals(listOf("z", "y", "x"), sync.settings.ownFolders("a"))
        bridge.resetOrder()
        assertEquals(DEFAULT_FOLDER_ORDER, sync.settings.folderOrder)
        assertTrue(sync.settings.ownFolders("a").isEmpty())
    }

    @Test
    fun arrangedAccountsAndBack() {
        addAccount("a")
        addAccount("b")
        fun ids() = sync.currentState().accounts.map { it.account.id }
        bridge.setAccountOrder(listOf("b", "a"))
        runBlocking { eventually { ids() == listOf("b", "a") } }
        assertEquals(listOf("b", "a"), ids())
        assertTrue(runBlocking { bridge.states.first { it.accountsArranged } }.accountsArranged)
        bridge.resetOrder()
        runBlocking { eventually { ids() == listOf("a", "b") } }
        assertEquals(listOf("a", "b"), ids())
        assertFalse(runBlocking { bridge.states.first { !it.accountsArranged } }.accountsArranged)
    }
}
