package com.prudii.mail.mail.graph

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val HOUR = 3_600_000L

@RunWith(RobolectricTestRunner::class)
class OutlookBellTest {
    /** Every call of idle plays the next script. */
    private class Scripted(vararg scripts: List<IdleEvent>) : ImapClient {
        private val queue = scripts.toMutableList()
        var calls = 0
        override suspend fun inboxState(config: ImapConfig) = FolderState(1, 1, 0)
        override fun idle(config: ImapConfig, refreshMillis: () -> Long, renew: Flow<Unit>): Flow<IdleEvent> {
            calls++
            return flowOf(*queue.removeAt(0).toTypedArray())
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = 1_000_000L
    private val state = BellState(context)

    private fun outlook(account: String = "a") =
        ImapConfig(OUTLOOK_IMAP_HOST, 993, "u", ImapAuth.OAuth(account) { "t" })

    private fun bell(client: ImapClient, state: BellState = this.state) = OutlookBell(client, state) { now }

    private suspend fun OutlookBell.run(config: ImapConfig) = idle(config, { 1L }, emptyFlow()).toList()

    private val login = listOf<IdleEvent>(IdleEvent.NeedsLogin)
    private val lost = listOf<IdleEvent>(IdleEvent.Lost(0))
    private val net = listOf<IdleEvent>(IdleEvent.Lost(0, ConnectionTrouble.UNREACHABLE))

    @Test
    fun otherServersAreLeftAlone() = runTest {
        val gmail = ImapConfig("imap.gmail.com", 993, "u", ImapAuth.OAuth("a") { "t" })
        assertEquals(login, bell(Scripted(login)).run(gmail))
        val plain = ImapConfig(OUTLOOK_IMAP_HOST, 993, "u", ImapAuth.Password("p"))
        assertEquals(login, bell(Scripted(login)).run(plain))
    }

    @Test
    fun aRefusedLoginNeverPausesTheAccount() = runTest {
        assertEquals(lost, bell(Scripted(login)).run(outlook()))
    }

    @Test
    fun theThirdFailureInARowGivesUp() = runTest {
        val b = bell(Scripted(login, lost, login))
        assertEquals(lost, b.run(outlook()))
        assertEquals(lost, b.run(outlook()))
        assertEquals(listOf(IdleEvent.NotSupported), b.run(outlook()))
    }

    @Test
    fun readyStartsTheCountAgain() = runTest {
        val b = bell(Scripted(login, login, listOf(IdleEvent.Ready, IdleEvent.Lost(60_000)), login, login))
        val all = (1..5).map { b.run(outlook()) }.flatten()
        assertFalse(IdleEvent.NotSupported in all)
    }

    @Test
    fun accountsAreCountedApart() = runTest {
        val b = bell(Scripted(login, login, login, login))
        assertEquals(lost, b.run(outlook("a")))
        assertEquals(lost, b.run(outlook("a")))
        // A shared count would give up here, as this is the third failure overall.
        assertEquals(lost, b.run(outlook("b")))
        // The third failure of a.
        assertEquals(listOf(IdleEvent.NotSupported), b.run(outlook("a")))
    }

    @Test
    fun theNextTryComesAfterADay() = runTest {
        val b = bell(Scripted(login, login, login))
        repeat(3) { b.run(outlook()) }
        assertFalse(state.retryDue("a", now + 24 * HOUR - 60_000))
        assertTrue(state.retryDue("a", now + 24 * HOUR))
        assertFalse(state.retryDue("a", now + 25 * HOUR))
    }

    @Test
    fun afterNetworkTroubleItComesAfterAnHour() = runTest {
        val b = bell(Scripted(net, net, net))
        repeat(3) { b.run(outlook()) }
        assertFalse(state.retryDue("a", now + HOUR - 1))
        assertTrue(state.retryDue("a", now + HOUR))
    }

    @Test
    fun theWaitSurvivesARestart() = runTest {
        val b = bell(Scripted(login, login, login))
        repeat(3) { b.run(outlook()) }
        val again = BellState(context)
        assertFalse(again.retryDue("a", now + HOUR))
        assertTrue(again.retryDue("a", now + 24 * HOUR))
    }

    @Test
    fun notSupportedByTheServerGivesUpAtOnce() = runTest {
        val b = bell(Scripted(listOf(IdleEvent.NotSupported)))
        assertEquals(listOf(IdleEvent.NotSupported), b.run(outlook()))
        assertFalse(state.retryDue("a", now + 24 * HOUR - 1))
        assertTrue(state.retryDue("a", now + 24 * HOUR))
    }

    @Test
    fun forgetRemovesTheWait() {
        state.scheduleRetry("a", now)
        state.forget("a")
        assertFalse(state.retryDue("a", now + 48 * HOUR))
    }
}
