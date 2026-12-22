package com.prudii.mail

import android.net.ConnectivityManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.pop3.Pop3Security
import com.prudii.mail.proto.FetchOutcome
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.ServerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

private val COUNTED = ServerSettings(AccountKind.POP3, "pop.example.org", 995, Pop3Security.TLS, "bert")

class InboxBridgeTest : ProtoTestBase() {
    private val online = MutableStateFlow(true)
    private var accountScreens = 0
    private val bridge by lazy { InboxBridge(sync, online) { accountScreens++ } }

    private fun now() = runBlocking { bridge.states.first() }

    @Test
    fun aFetchedAccountHasNoTrouble() {
        assertTrue(now().known.isEmpty())
        addAccount("a")
        val state = now()
        assertEquals(setOf("a"), state.known)
        assertTrue(state.online)
        assertTrue(state.fetching.isEmpty() && state.needsLogin.isEmpty() && state.failing.isEmpty() && state.countOnly.isEmpty())
        assertNull(state.pause)
        online.value = false
        assertEquals(state.copy(online = false), now())
    }

    @Test
    fun aRefusedLoginTellsSinceWhen() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        assertEquals(mapOf("a" to app.now), now().needsLogin)
        bridge.signInAgain("a")
        assertEquals(1, accountScreens)
    }

    @Test
    fun countedAndFailingAccountsAreNamed() {
        addAccount("p", COUNTED)
        app.imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        addAccount("a")
        assertEquals(setOf("p"), now().countOnly)
        assertEquals(setOf("a"), now().failing)
        assertTrue(account("a").outcome is FetchOutcome.Failed)
    }

    @Test
    fun aPauseIsHandledOnTheAccountScreen() {
        addAccount("a")
        val from = app.now
        pass(61)
        sync.returnedToApp()
        assertEquals(from..app.now, now().pause)
        bridge.fixPause()
        assertEquals(1, accountScreens)
        sync.samsungStepDone()
        assertNull(now().pause)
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
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { onlineStates(app).collect { seen += it } }
        assertEquals(listOf(true), seen)
        val callback = network.networkCallbacks.last()
        val active = app.getSystemService(ConnectivityManager::class.java).activeNetwork!!
        callback.onLost(active)
        callback.onAvailable(active)
        assertEquals(listOf(true, false, true), seen)
    }
}
