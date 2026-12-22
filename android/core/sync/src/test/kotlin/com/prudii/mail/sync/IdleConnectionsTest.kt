package com.prudii.mail.sync

import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapConfig
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SECOND = 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class IdleConnectionsTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val client = FakeImapClient()
    private val now get() = scope.testScheduler.currentTime

    private val host = object : IdleHost {
        val fetched = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        val rejected = mutableListOf<Pair<String, Int>>()
        val loginVersions = mutableMapOf<String, Int>()
        val droppedAccounts = mutableListOf<String>()
        var wakeAt: Long? = null
        var awake = false

        override fun fetch(accountId: String) {
            fetched += accountId
        }

        override fun wakeAt(elapsedMillis: Long?) {
            wakeAt = elapsedMillis
        }

        override fun stayAwake(on: Boolean) {
            awake = on
        }

        override fun loginVersion(accountId: String) = loginVersions[accountId] ?: 0
        override fun notSupported(accountId: String, loginVersion: Int) {
            unsupported += accountId
        }

        override fun dropped(accountId: String) {
            droppedAccounts += accountId
        }

        override fun loginRejected(accountId: String, loginVersion: Int) {
            rejected += accountId to loginVersion
        }
    }

    private var lookup: suspend (String) -> ImapConfig? = ::fakeConfig

    private val connections by lazy {
        IdleConnections(scope.backgroundScope, client, { lookup(it) }, host) { now }
    }

    private fun test(body: suspend TestScope.() -> Unit) = scope.runTest { body() }

    private fun start(vararg ids: String) {
        connections.setAccounts(ids.toSet())
        scope.runCurrent()
    }

    private fun send(index: Int, event: IdleEvent) {
        client.connections[index].send(event)
        scope.runCurrent()
    }

    /** The alarm goes off at its time. */
    private fun fireAlarm() {
        val at = checkNotNull(host.wakeAt) { "no alarm" }
        if (at > now) scope.advanceTimeBy(at - now)
        connections.wake()
        scope.runCurrent()
    }

    /** Loses the newest connection and reconnects through the alarm; returns the wait. */
    private fun loseAndReconnect(afterMillis: Long = 0): Long {
        val lostAt = now
        val count = client.connections.size
        send(count - 1, IdleEvent.Lost(afterMillis))
        while (client.connections.size == count) fireAlarm()
        return now - lostAt
    }

    @Test
    fun refreshIsHalvedAfterTwoEarlyDrops() {
        assertEquals(25, nextRefresh(25, 1))
        assertEquals(12, nextRefresh(25, 2))
        assertEquals(5, nextRefresh(6, 2))
    }

    @Test
    fun aDropAfterReadyIsReportedOnce() = test {
        start("a", "b")
        send(0, IdleEvent.Ready)
        send(0, IdleEvent.Lost(60_000))
        assertEquals(listOf("a"), host.droppedAccounts)
        send(1, IdleEvent.Lost(0))
        assertEquals(listOf("a"), host.droppedAccounts)
    }

    @Test
    fun backoffGrowsToFiveMinutes() {
        assertEquals(listOf(30, 60, 120, 300, 300), (1..5).map(::backoffSeconds))
    }

    @Test
    fun fetchesAfterConnectingAndOnEveryChange() = test {
        start("a")
        assertTrue(host.fetched.isEmpty())
        send(0, IdleEvent.Ready)
        assertEquals(listOf("a"), host.fetched)
        send(0, IdleEvent.Changed)
        assertEquals(listOf("a", "a"), host.fetched)
        // A renewed IDLE has missed nothing.
        send(0, IdleEvent.Ready)
        assertEquals(listOf("a", "a"), host.fetched)
    }

    @Test
    fun fetchesWhileTheConnectionDoesNotComeUp() = test {
        start("a")
        send(0, IdleEvent.Lost(0))
        assertEquals(listOf("a"), host.fetched)
        loseAndReconnect()
        send(1, IdleEvent.Lost(0))
        assertEquals(listOf("a", "a"), host.fetched)
    }

    @Test
    fun noExtraFetchWhenAReadyConnectionDrops() = test {
        start("a")
        send(0, IdleEvent.Ready)
        send(0, IdleEvent.Lost(60_000))
        assertEquals(listOf("a"), host.fetched)
    }

    @Test
    fun noFetchWithoutNetworkWhileTheConnectionDoesNotComeUp() = test {
        start("a")
        connections.networkLost()
        send(0, IdleEvent.Lost(0))
        assertTrue(host.fetched.isEmpty())
    }

    @Test
    fun awakeOnlyWhileConnecting() = test {
        start("a", "b")
        assertTrue(host.awake)
        send(0, IdleEvent.Ready)
        assertTrue(host.awake)
        send(1, IdleEvent.Lost(0))
        assertFalse(host.awake)
    }

    @Test
    fun newPlanLeavesOtherConnectionsAlone() = test {
        start("a", "b")
        send(0, IdleEvent.Ready)
        start("a", "c")
        assertEquals(listOf("a", "b", "c"), client.accounts)
        assertEquals(listOf("a", "c"), client.open)

        start()
        assertTrue(client.open.isEmpty())
        assertNull(host.wakeAt)
        assertFalse(host.awake)
    }

    @Test
    fun rejectedLoginIsNotRepeated() = test {
        start("a")
        send(0, IdleEvent.NeedsLogin)
        assertEquals(listOf("a" to 0), host.rejected)
        assertNull(host.wakeAt)
        start("a")
        connections.networkAvailable("wifi")
        connections.networkAvailable("mobile")
        connections.wake()
        runCurrent()
        assertEquals(1, client.connections.size)

        host.loginVersions["a"] = 1
        start("a")
        assertEquals(2, client.connections.size)
    }

    @Test
    fun newLoginReplacesAWorkingConnection() = test {
        start("a", "b")
        send(0, IdleEvent.Ready)
        host.loginVersions["a"] = 1
        start("a", "b")
        assertEquals(listOf("a", "b", "a"), client.accounts)
        assertEquals(listOf("b", "a"), client.open)
    }

    @Test
    fun serverWithoutIdleIsReportedOnce() = test {
        start("a")
        send(0, IdleEvent.NotSupported)
        assertEquals(listOf("a"), host.unsupported)
        assertNull(host.wakeAt)
        start("a")
        assertEquals(1, client.connections.size)
    }

    @Test
    fun reconnectsWaitForTheAlarm() = test {
        start("a")
        send(0, IdleEvent.Lost(0))
        assertEquals(now + 30 * SECOND, host.wakeAt)
        // Time alone does nothing: it would stand still while the device sleeps.
        advanceTimeBy(10 * MIN)
        assertEquals(1, client.connections.size)
        fireAlarm()
        assertEquals(2, client.connections.size)
    }

    @Test
    fun waitsGrowUntilAConnectionWasStable() = test {
        start("a")
        assertEquals(30 * SECOND, loseAndReconnect())
        assertEquals(60 * SECOND, loseAndReconnect())
        assertEquals(120 * SECOND, loseAndReconnect())
        // Being connected for a moment is not enough.
        assertEquals(300 * SECOND, loseAndReconnect(afterMillis = 10 * SECOND))
        assertEquals(30 * SECOND, loseAndReconnect(afterMillis = 5 * MIN))
        assertEquals(60 * SECOND, loseAndReconnect())
    }

    @Test
    fun alarmRenewsAllConnections() = test {
        start("a", "b")
        send(0, IdleEvent.Ready)
        send(1, IdleEvent.Ready)
        assertTrue(checkNotNull(host.wakeAt) <= 25 * MIN)
        assertFalse(host.awake)

        fireAlarm()
        assertEquals(listOf(1, 1), client.connections.map { it.renewals })
        assertTrue(host.awake)
        send(0, IdleEvent.Ready)
        send(1, IdleEvent.Ready)
        assertFalse(host.awake)
        assertEquals(2, client.connections.size)
        assertTrue(checkNotNull(host.wakeAt) in now + 20 * MIN..now + 25 * MIN)
    }

    @Test
    fun reconnectAlarmDoesNotRenewOthers() = test {
        start("a", "b")
        send(0, IdleEvent.Ready)
        send(1, IdleEvent.Lost(0))
        fireAlarm()
        assertEquals(listOf("a", "b", "b"), client.accounts)
        assertEquals(0, client.connections[0].renewals)
    }

    @Test
    fun earlyDropsShortenTheRefresh() = test {
        fun refresh() = client.connections.last().refreshMillis()
        start("a")
        repeat(2) {
            assertEquals(25 * MIN, refresh())
            send(it, IdleEvent.Ready)
            loseAndReconnect(afterMillis = 10 * MIN)
        }
        assertEquals(12 * MIN, refresh())
        send(2, IdleEvent.Ready)
        assertTrue(checkNotNull(host.wakeAt) <= now + 12 * MIN)
    }

    @Test
    fun successfulRenewalForgetsEarlyDrops() = test {
        start("a")
        send(0, IdleEvent.Ready)
        loseAndReconnect(afterMillis = 10 * MIN)
        send(1, IdleEvent.Ready)
        send(1, IdleEvent.Ready)
        loseAndReconnect(afterMillis = 30 * MIN)
        assertEquals(25 * MIN, client.connections.last().refreshMillis())
    }

    @Test
    fun failedConnectsDoNotShortenTheRefresh() = test {
        start("a")
        repeat(3) { loseAndReconnect() }
        assertEquals(25 * MIN, client.connections.last().refreshMillis())
    }

    @Test
    fun onlyARealNetworkChangeReconnects() = test {
        start("a")
        send(0, IdleEvent.Ready)
        connections.networkAvailable("wifi")
        connections.networkAvailable("wifi")
        runCurrent()
        assertEquals(1, client.connections.size)

        connections.networkAvailable("mobile")
        runCurrent()
        assertEquals(2, client.connections.size)
        assertEquals(listOf("a"), client.open)
    }

    @Test
    fun networkChangeStartsTheWaitsAnew() = test {
        start("a")
        connections.networkAvailable("wifi")
        repeat(3) { loseAndReconnect() }
        send(3, IdleEvent.Lost(0))
        connections.networkAvailable("mobile")
        runCurrent()
        assertEquals(5, client.connections.size)
        assertEquals(30 * SECOND, loseAndReconnect())
    }

    @Test
    fun offlineAccountsWaitForTheNetworkWithoutRetries() = test {
        start("a")
        connections.networkAvailable("wifi")
        send(0, IdleEvent.Ready)
        connections.networkLost()
        send(0, IdleEvent.Lost(MIN))
        // Only the shared refresh is left.
        assertTrue(checkNotNull(host.wakeAt) > now + 20 * MIN)

        connections.networkAvailable("wifi")
        runCurrent()
        assertEquals(2, client.connections.size)
    }

    @Test
    fun missingSettingsAreLookedUpAgainAtTheNextRefresh() = test {
        lookup = { null }
        start("a")
        assertTrue(client.connections.isEmpty())
        assertFalse(host.awake)
        lookup = ::fakeConfig
        fireAlarm()
        assertEquals(1, client.connections.size)
    }

    @Test
    fun hangingLookupEndsAsALostConnection() = test {
        lookup = { awaitCancellation() }
        start("a")
        assertTrue(host.awake)
        advanceTimeBy(30 * SECOND)
        runCurrent()
        assertFalse(host.awake)
        assertEquals(now + 30 * SECOND, host.wakeAt)
        lookup = ::fakeConfig
        fireAlarm()
        assertEquals(1, client.connections.size)
    }

    @Test
    fun refreshReconnectsWhatIsStillConnecting() = test {
        start("a", "b")
        send(1, IdleEvent.Ready)
        fireAlarm()
        assertEquals(listOf("a", "b", "a"), client.accounts)
        assertEquals(listOf("b", "a"), client.open)
        assertEquals(1, client.connections[1].renewals)
    }

    @Test
    fun failingLookupIsRetriedLater() = test {
        lookup = { throw IOException("broken") }
        start("a")
        assertFalse(host.awake)
        assertEquals(now + 30 * SECOND, host.wakeAt)
        lookup = ::fakeConfig
        fireAlarm()
        assertEquals(1, client.connections.size)
    }
}
