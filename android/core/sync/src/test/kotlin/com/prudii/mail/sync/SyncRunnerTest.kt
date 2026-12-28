package com.prudii.mail.sync

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.net.reportCause
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager

@OptIn(ExperimentalCoroutinesApi::class)
class SyncRunnerTest : SyncTestBase() {
    @Test
    fun parallelTriggersRunOnce() = testScope.runTest {
        store.put("a")
        syncer.onSync = { delay(1_000); SyncResult.Ok(1) }
        val first = async { core.runner.runDue(SyncTrigger.ALARM) }
        val second = async { core.runner.runDue(SyncTrigger.WATCHDOG) }

        assertEquals(mapOf("a" to SyncResult.Ok(1)), first.await())
        assertEquals(emptyMap<String, SyncResult>(), second.await())
        assertEquals(listOf("a"), syncer.calls)
    }

    @Test
    fun aFullRunThatSucceededRemembersItsStart() = testScope.runTest {
        store.put("a")
        val before = now
        core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        assertEquals(before, core.pauses.fullRunAt("a"))
        assertEquals(listOf(FetchScope.ALL), syncer.scopes)
    }

    @Test
    fun aFailedRunAndACoreRunDoNotRememberAFullOne() = testScope.runTest {
        store.put("a")
        syncer.onSync = { SyncResult.Failed }
        core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        assertEquals(null, core.pauses.fullRunAt("a"))

        core.pauses.markFullRun("a", now - 1_000)
        core.settings.coreFoldersOnly = true
        syncer.onSync = { SyncResult.Ok(0) }
        core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        assertEquals(FetchScope.CORE, syncer.scopes.last())
        assertEquals(now - 1_000, core.pauses.fullRunAt("a"))
    }

    @Test
    fun anOldFullRunTurnsTheNextBackgroundRunIntoAFullOne() = testScope.runTest {
        store.put("a")
        core.settings.coreFoldersOnly = true
        core.pauses.markFullRun("a", now - 7 * 3_600_000L)
        core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        assertEquals(listOf(FetchScope.ALL), syncer.scopes)
    }

    @Test
    fun newMailsAreLogged() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = { if (it == "a") SyncResult.Ok(2) else SyncResult.Failed }
        core.runner.runDue(SyncTrigger.ALARM)
        val lines = core.log.csv().trimEnd().lines().drop(1)
        assertTrue(lines.any { it.endsWith(",ok,2,") })
        assertTrue(lines.any { it.endsWith(",failed,,") })
    }

    @Test
    fun oneBrokenAccountDoesNotStopOthers() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = { if (it == "a") throw IOException("broken") else SyncResult.Ok(2) }

        val results = core.runner.runDue(SyncTrigger.ALARM)

        assertEquals(mapOf("a" to SyncResult.Failed, "b" to SyncResult.Ok(2)), results)
        assertEquals(listOf("failed", "ok"), loggedResults)
    }

    @Test
    fun timeoutInsideTheSyncerIsAFailure() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = {
            if (it == "a") withTimeout(1_000) { awaitCancellation() }
            delay(2_000)
            SyncResult.Ok(0)
        }
        assertEquals(
            mapOf("a" to SyncResult.Failed, "b" to SyncResult.Ok(0)),
            core.runner.runDue(SyncTrigger.ALARM),
        )
    }

    @Test
    fun strayCancellationDoesNotStopOthers() = testScope.runTest {
        store.put("a")
        store.put("b")
        syncer.onSync = {
            if (it == "a") throw CancellationException("stray")
            delay(1_000)
            SyncResult.Ok(0)
        }
        assertEquals(
            mapOf("a" to SyncResult.Failed, "b" to SyncResult.Ok(0)),
            core.runner.runDue(SyncTrigger.ALARM),
        )
        assertEquals(listOf("failed", "ok"), loggedResults)
    }

    @Implements(ConnectivityManager::class)
    class BrokenConnectivity : ShadowConnectivityManager() {
        @Implementation
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities =
            throw SecurityException()
    }

    @Test
    @Config(shadows = [BrokenConnectivity::class])
    fun unreadableNetworkStopsNeitherSyncNorEvents() = testScope.runTest {
        store.put("a")
        assertEquals(mapOf("a" to SyncResult.Ok(0)), core.runner.runDue(SyncTrigger.ALARM))
        core.log.record(AccountKind.POP3, SyncWord.UIDL_RESET)
        assertEquals(listOf("ok", "uidl-reset"), loggedResults)
        assertEquals(listOf("other", "other"), core.log.entries().map { it.network })
    }

    @Test
    fun cancellationIsNotSwallowed() = testScope.runTest {
        store.put("a")
        syncer.onSync = { awaitCancellation() }
        val run = launch { core.runner.runDue(SyncTrigger.ALARM) }
        runCurrent()
        run.cancel(CancellationException("stop"))
        run.join()
        assertEquals(listOf("cancelled"), loggedResults)

        // The lock is free again.
        syncer.onSync = { SyncResult.Ok(0) }
        advanceTimeBy(5 * MIN)
        assertEquals(1, core.runner.runDue(SyncTrigger.ALARM).size)
    }

    @Test
    fun needsLoginPausesAccount() = testScope.runTest {
        store.put("a")
        syncer.onSync = { SyncResult.NeedsLogin }
        core.runner.runDue(SyncTrigger.ALARM)
        assertTrue(alarms.isEmpty())

        advanceTimeBy(60 * MIN)
        core.runner.runDue(SyncTrigger.ALARM)
        app.syncCore = newCore()
        core.runner.runDue(SyncTrigger.WATCHDOG)
        assertEquals(1, syncer.calls.size)

        core.pauses.loginChanged("a")
        core.runner.runDue(SyncTrigger.ALARM)
        assertEquals(2, syncer.calls.size)
    }

    @Test
    fun resultOfTheOldLoginDoesNotPauseTheNewOne() = testScope.runTest {
        store.put("a")
        syncer.onSync = { core.pauses.loginChanged("a"); SyncResult.NeedsLogin }
        core.runner.runDue(SyncTrigger.ALARM)
        assertFalse(core.pauses.needsLogin("a"))
        assertEquals(1, alarms.size)
    }

    @Test
    fun retryLaterIsRespected() = testScope.runTest {
        store.put("a")
        val notBefore = now + 10 * MIN
        syncer.onSync = { SyncResult.RetryLater(notBefore) }
        core.runner.runDue(SyncTrigger.ALARM)

        advanceTimeBy(5 * MIN)
        app.syncCore = newCore()
        core.runner.runDue(SyncTrigger.ALARM)
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
        advanceTimeBy(5 * MIN - 1)
        core.runner.runDue(SyncTrigger.WATCHDOG)
        assertEquals(1, syncer.calls.size)

        advanceTimeBy(1)
        core.runner.runDue(SyncTrigger.ALARM)
        assertEquals(2, syncer.calls.size)
    }

    @Test
    fun lostRunCausesNoAlarmStorm() = testScope.runTest {
        store.put("a")
        store.losesRuns = true
        core.runner.runDue(SyncTrigger.ALARM)
        assertEquals(listOf(now + 5 * MIN), alarmTimes)
    }

    @Test
    fun onlyTheWatchdogRunsMinutesEarly() = testScope.runTest {
        store.put("a", mode = SyncMode.EVERY_15, lastRunAt = now - 11 * MIN)
        core.runner.runDue(SyncTrigger.ALARM)
        assertTrue(syncer.calls.isEmpty())
        core.runner.runDue(SyncTrigger.WATCHDOG)
        assertEquals(listOf("a"), syncer.calls)
    }

    @Test
    fun logHoldsPlannedAndRealTime() = testScope.runTest {
        store.put("a", lastRunAt = now - 6 * MIN)
        val startedAt = now
        syncer.onSync = { delay(2_000); SyncResult.Ok(0) }
        core.runner.runDue(SyncTrigger.ALARM)

        val entry = core.log.entries().single()
        assertEquals(startedAt - MIN, entry.plannedAt)
        assertEquals(startedAt, entry.startedAt)
        assertEquals(startedAt + 2_000, entry.endedAt)
        assertEquals("alarm", entry.trigger)
    }

    @Test
    fun chosenAccountsRunAlthoughNotDue() = testScope.runTest {
        store.put("a", lastRunAt = now)
        store.put("manual", mode = SyncMode.MANUAL)
        store.put("other")
        assertEquals(
            mapOf("a" to SyncResult.Ok(0), "manual" to SyncResult.Ok(0)),
            core.runner.runAccounts(setOf("a", "manual", "unknown"), SyncTrigger.MANUAL),
        )
        assertEquals(listOf("a", "manual"), syncer.calls)
        assertEquals(listOf(null, null), core.log.entries().map { it.plannedAt })
    }

    @Test
    fun chosenAccountsRespectPauses() = testScope.runTest {
        store.put("login")
        store.put("held")
        syncer.onSync = {
            if (it == "login") SyncResult.NeedsLogin else SyncResult.RetryLater(now + 60 * MIN)
        }
        core.runner.runDue(SyncTrigger.ALARM)
        assertTrue(core.runner.runAccounts(setOf("login", "held"), SyncTrigger.MANUAL).isEmpty())
        assertEquals(2, syncer.calls.size)
    }

    @Test
    fun chosenAccountsWaitForARunInProgress() = testScope.runTest {
        store.put("a")
        var running = 0
        syncer.onSync = {
            assertEquals(1, ++running)
            delay(1_000)
            running--
            SyncResult.Ok(0)
        }
        launch { core.runner.runDue(SyncTrigger.ALARM) }
        launch { core.runner.runAccounts(setOf("a"), SyncTrigger.MANUAL) }
        advanceTimeBy(2_001)
        assertEquals(listOf("a", "a"), syncer.calls)
    }

    @Test
    fun theLogNamesWhyARunFailed() = testScope.runTest {
        store.put("a")
        store.put("b")
        store.put("c")
        syncer.onSync = {
            when (it) {
                "a" -> { reportCause("inbox-graph-refused-403"); SyncResult.Failed }
                "b" -> throw IllegalStateException("me@example.test")
                else -> SyncResult.Ok(0)
            }
        }
        core.runner.runDue(SyncTrigger.ALARM)
        val byResult = core.log.entries().associate { it.startedAt to it }.values.groupBy { it.result }
        assertEquals(setOf("inbox-graph-refused-403", "error-illegalstateexception"), byResult.getValue("failed").map { it.cause }.toSet())
        assertEquals(listOf(null), byResult.getValue("ok").map { it.cause })
        assertFalse(core.log.csv(), "example" in core.log.csv())
    }
}
