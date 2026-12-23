package com.prudii.mail.mail.pop3

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val MINUTE = 60_000L
private const val DAY = 24 * 60 * MINUTE
private const val SLACK = 5_000L

@RunWith(RobolectricTestRunner::class)
class Pop3ProbeTest {
    private val config = Pop3Config("localhost", 995, Pop3Security.TLS, "user", "secret")
    private var answer: () -> Pop3Listing = { uidls("1") }
    private var connections = 0
    private var now = 100 * DAY
    private var mode = SyncMode.EVERY_5
    private val events = mutableListOf<Pair<AccountKind, String>>()
    private val client = object : Pop3Client {
        override suspend fun list(config: Pop3Config): Pop3Listing {
            connections++
            return answer()
        }

        override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> =
            throw UnsupportedOperationException()
    }
    private val accounts = object : AccountStore {
        override suspend fun schedules() =
            listOf(AccountSchedule("a", AccountKind.POP3, mode, IdleSupport.NO, null))
        override suspend fun markRun(id: String, at: Long) = Unit
        override suspend fun setIdle(id: String, idle: IdleSupport) = Unit
    }

    // A new store each time stands for a new process.
    private val store get() = PrefsPop3StateStore(ApplicationProvider.getApplicationContext<Context>())
    private val probe
        get() = Pop3Probe(
            client,
            { if (it == "a") config else null },
            store,
            accounts,
            { kind, event -> events += kind to event },
            { now },
        )

    private fun uidls(vararg values: String) = Pop3Listing.Uidls(values.toList(), null)

    private fun range(prefix: String, count: Int) =
        Pop3Listing.Uidls(List(count) { "$prefix$it" }, null)

    private suspend fun run(listing: Pop3Listing): SyncResult {
        answer = { listing }
        return probe.sync("a")
    }

    private fun retryIn(minutes: Int) = SyncResult.RetryLater(now + minutes * MINUTE)

    @Test
    fun firstRunReportsNothing() {
        assertEquals(emptySet<String>(), newUidls(null, listOf("1", "2")))
    }

    @Test
    fun findsOnlyNew() {
        assertEquals(setOf("2"), newUidls(setOf("1"), listOf("1", "2", "2")))
    }

    @Test
    fun backoffDoublesUpToAnHour() {
        assertEquals(10, pop3BackoffMinutes(5, 1))
        assertEquals(20, pop3BackoffMinutes(5, 2))
        assertEquals(60, pop3BackoffMinutes(5, 4))
        assertEquals(60, pop3BackoffMinutes(5, 1_000))
        assertEquals(60, pop3BackoffMinutes(60, 1))
    }

    @Test
    fun newMailsAreCountedOnce() = runTest {
        assertEquals(SyncResult.Ok(0), run(uidls("1", "2")))
        assertEquals(SyncResult.Ok(2), run(uidls("2", "3", "4")))
        assertEquals(SyncResult.Ok(0), run(uidls("2", "3", "4")))
    }

    @Test
    fun emptyMailboxIsAKnownState() = runTest {
        assertNull(store.load("a").knownUidls)
        assertEquals(SyncResult.Ok(0), run(uidls()))
        assertEquals(emptySet<String>(), store.load("a").knownUidls)
        assertEquals(SyncResult.Ok(1), run(uidls("1")))
    }

    @Test
    fun allUidlsChanged() = runTest {
        run(range("old", 50))
        assertEquals(SyncResult.Ok(0), run(range("new", 50)))
        assertEquals(listOf(AccountKind.POP3 to "uidl-reset"), events)
        assertEquals(range("new", 50).values.toSet(), store.load("a").knownUidls)
    }

    @Test
    fun fiveMessagesOnBothSidesMakeAReset() = runTest {
        run(range("old", 5))
        assertEquals(SyncResult.Ok(0), run(range("new", 5)))
        assertEquals(1, events.size)
    }

    @Test
    fun smallMailboxesStillReportNewMail() = runTest {
        // Everything was removed elsewhere and something new arrived.
        run(range("a", 4))
        assertEquals(SyncResult.Ok(50), run(range("b", 50)))
        assertEquals(SyncResult.Ok(4), run(range("c", 4)))
        run(uidls("1", "2"))
        assertEquals(SyncResult.Ok(1), run(uidls("3")))
        assertEquals(emptyList<Pair<AccountKind, String>>(), events)
    }

    @Test
    fun oneKnownUidlIsEnoughToCount() = runTest {
        run(range("old", 50))
        val next = Pop3Listing.Uidls(listOf("old0") + range("new", 9).values, null)
        assertEquals(SyncResult.Ok(9), run(next))
    }

    @Test
    fun inUseWaits() = runTest {
        run(uidls("1"))
        assertEquals(retryIn(10), run(Pop3Listing.InUse))
        now += 10 * MINUTE
        assertEquals(retryIn(20), run(Pop3Listing.TooSoon))
        assertEquals(setOf("1"), store.load("a").knownUidls)
    }

    @Test
    fun successResetsTheBackoff() = runTest {
        run(Pop3Listing.InUse)
        now += 10 * MINUTE
        run(uidls("1"))
        assertEquals(retryIn(10), run(Pop3Listing.InUse))
    }

    @Test
    fun callDuringBackoffDoesNotConnect() = runTest {
        val wait = run(Pop3Listing.InUse)
        now += MINUTE
        assertEquals(wait, run(uidls("1")))
        assertEquals(1, connections)
    }

    @Test
    fun backoffFollowsTheChosenInterval() = runTest {
        val minutes = mapOf(
            SyncMode.INSTANT to 10, SyncMode.MANUAL to 10, SyncMode.EVERY_5 to 10,
            SyncMode.EVERY_15 to 30, SyncMode.EVERY_30 to 60, SyncMode.EVERY_60 to 60,
        )
        for ((chosen, wait) in minutes) {
            store.forget("a")
            mode = chosen
            assertEquals(chosen.name, retryIn(wait), run(Pop3Listing.InUse))
        }
    }

    @Test
    fun loginDelayWaits() = runTest {
        assertEquals(SyncResult.Ok(0), run(Pop3Listing.Uidls(listOf("1"), 900)))
        // A few seconds early is allowed, see loginDelayCountsFromTheStartOfTheSession.
        val earliest = now + 15 * MINUTE - SLACK
        now = earliest - 1
        assertEquals(SyncResult.RetryLater(earliest), run(uidls("1", "2")))
        assertEquals(1, connections)
        now = earliest
        assertEquals(SyncResult.Ok(1), run(uidls("1", "2")))
    }

    @Test
    fun loginDelayCountsFromTheStartOfTheSession() = runTest {
        val start = now
        answer = {
            now += 20_000
            Pop3Listing.Uidls(listOf("1"), 900)
        }
        probe.sync("a")
        // One interval later; this time less passed between the start of the run and the probe.
        now = start + 15 * MINUTE - 2_000
        assertEquals(SyncResult.Ok(1), run(uidls("1", "2")))
        assertEquals(2, connections)
    }

    @Test
    fun hugeLoginDelayIsCappedAtOneDay() = runTest {
        run(Pop3Listing.Uidls(listOf("1"), Int.MAX_VALUE))
        assertEquals(SyncResult.RetryLater(now + DAY - SLACK), run(uidls("1")))
    }

    @Test
    fun clockMovedBackDoesNotBlock() = runTest {
        run(Pop3Listing.Uidls(listOf("1"), 900))
        now -= 2 * DAY
        assertEquals(SyncResult.Ok(0), run(uidls("1")))
        assertEquals(2, connections)
    }

    @Test
    fun clockMovedBackAnHourDoesNotBlock() = runTest {
        for (wait in listOf(Pop3Listing.InUse, Pop3Listing.Uidls(listOf("1"), 900))) {
            store.forget("a")
            run(wait)
            val before = connections
            now -= 60 * MINUTE
            assertEquals(SyncResult.Ok(0), run(uidls("1")))
            assertEquals(before + 1, connections)
        }
    }

    @Test
    fun failuresKeepTheState() = runTest {
        run(uidls("1"))
        val before = store.load("a")
        answer = { throw Pop3UnavailableException("offline") }
        assertEquals(SyncResult.Failed, probe.sync("a"))
        assertEquals(SyncResult.NeedsLogin, run(Pop3Listing.NeedsLogin))
        assertEquals(before, store.load("a"))
        assertEquals(SyncResult.Failed, probe.sync("unknown"))
    }

    @Test
    fun deletedAccountIsForgotten() = runTest {
        run(uidls("1"))
        store.forget("a")
        assertEquals(Pop3State(), store.load("a"))
    }
}
