package com.prudii.mail.mail.pop3

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult

private const val MAX_BACKOFF_MINUTES = 60

/** A longer wait is not believed: it would come from a broken server or a changed clock. */
internal const val MAX_WAIT_MILLIS = 24 * 60 * 60_000L

/**
 * The runner counts its interval from just before the probe starts. Without this slack, an
 * interval equal to the server's LOGIN-DELAY would come too early every time.
 */
internal const val LOGIN_DELAY_SLACK_MILLIS = 5_000L

/**
 * From this many messages on both sides, a listing without any known UIDL means that the server
 * renumbered the mailbox. Below it, "the old ones were removed elsewhere and new ones arrived"
 * is the likelier story.
 */
private const val UIDL_RESET_MIN_MESSAGES = 5

/** The UIDLs not seen before; [known] is null on the first fetch, which reports nothing. */
fun newUidls(known: Set<String>?, server: List<String>): Set<String> =
    if (known == null) emptySet() else server.toSet() - known

/** Doubles with every failure in a row, up to an hour. */
fun pop3BackoffMinutes(intervalMinutes: Int, failures: Int): Int =
    (intervalMinutes.toLong() shl failures.coerceIn(0, 10))
        .coerceAtMost(MAX_BACKOFF_MINUTES.toLong())
        .toInt()

private fun allUidlsChanged(known: Set<String>?, server: Set<String>): Boolean =
    known != null &&
        minOf(known.size, server.size) >= UIDL_RESET_MIN_MESSAGES &&
        server.none { it in known }

/**
 * [knownUidls] is null until the first successful fetch. [notBefore] is epoch
 * millis, and so is [waitSetAt], the time at which that wait was set.
 */
data class Pop3State(
    val knownUidls: Set<String>? = null,
    val failures: Int = 0,
    val notBefore: Long = 0,
    val waitSetAt: Long = 0,
)

/** Holds nothing secret. */
interface Pop3StateStore {
    suspend fun load(accountId: String): Pop3State
    suspend fun save(accountId: String, state: Pop3State)

    /** Call this when the account was deleted. */
    suspend fun forget(accountId: String)
}

class PrefsPop3StateStore(context: Context) : Pop3StateStore {
    private val prefs = context.getSharedPreferences("pop3-state", Context.MODE_PRIVATE)

    override suspend fun load(accountId: String) = Pop3State(
        // A UIDL has no line breaks, so they can separate them.
        knownUidls = prefs.getString(uidlsKey(accountId), null)
            ?.split('\n')?.filterTo(HashSet()) { it.isNotEmpty() },
        failures = prefs.getInt(failuresKey(accountId), 0),
        notBefore = prefs.getLong(notBeforeKey(accountId), 0),
        waitSetAt = prefs.getLong(waitSetAtKey(accountId), 0),
    )

    // commit, not apply: otherwise the same mails could count again after the process ended.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override suspend fun save(accountId: String, state: Pop3State) {
        prefs.edit()
            .putString(uidlsKey(accountId), state.knownUidls?.joinToString("\n"))
            .putInt(failuresKey(accountId), state.failures)
            .putLong(notBeforeKey(accountId), state.notBefore)
            .putLong(waitSetAtKey(accountId), state.waitSetAt)
            .commit()
    }

    override suspend fun forget(accountId: String) = prefs.edit()
        .remove(uidlsKey(accountId))
        .remove(failuresKey(accountId))
        .remove(notBeforeKey(accountId))
        .remove(waitSetAtKey(accountId))
        .apply()

    private fun uidlsKey(id: String) = "uidls:$id"
    private fun failuresKey(id: String) = "failures:$id"
    private fun notBeforeKey(id: String) = "notBefore:$id"
    private fun waitSetAtKey(id: String) = "waitSetAt:$id"
}

/** Counts new mails without fetching them. */
class Pop3Probe(
    private val client: Pop3Client,
    private val configs: Pop3ConfigLookup,
    private val states: Pop3StateStore,
    private val accounts: AccountStore,
    private val events: SyncEvents,
    private val clock: () -> Long = System::currentTimeMillis,
) : MailSyncer {
    override suspend fun sync(accountId: String): SyncResult {
        val config = configs.config(accountId) ?: return SyncResult.Failed
        val state = states.load(accountId)
        val now = clock()
        // Before waitSetAt the clock was moved back, so the wait means nothing any more.
        if (now >= state.waitSetAt && state.notBefore - now in 1..MAX_WAIT_MILLIS) {
            return SyncResult.RetryLater(state.notBefore)
        }
        // LOGIN-DELAY runs from one login to the next, not from the end of a session.
        val startedAt = clock()
        val listing = try {
            client.list(config)
        } catch (e: Pop3UnavailableException) {
            Log.w("PrudiiMail", "POP3 failed: ${e.message}")
            return SyncResult.Failed
        }
        return when (listing) {
            Pop3Listing.NeedsLogin -> SyncResult.NeedsLogin
            Pop3Listing.InUse, Pop3Listing.TooSoon -> backOff(accountId, state)
            is Pop3Listing.Uidls -> count(accountId, state.knownUidls, listing, startedAt)
        }
    }

    private suspend fun backOff(accountId: String, state: Pop3State): SyncResult {
        val failures = state.failures + 1
        val minutes = pop3BackoffMinutes(intervalMinutes(accountId), failures)
        val now = clock()
        val notBefore = now + minutes * 60_000L
        states.save(
            accountId,
            state.copy(failures = failures, notBefore = notBefore, waitSetAt = now),
        )
        return SyncResult.RetryLater(notBefore)
    }

    private suspend fun count(
        accountId: String,
        known: Set<String>?,
        listing: Pop3Listing.Uidls,
        startedAt: Long,
    ): SyncResult {
        val server = listing.values.toSet()
        val reset = allUidlsChanged(known, server)
        if (reset) events.record(AccountKind.POP3, "uidl-reset")
        val delayMillis = ((listing.loginDelaySeconds ?: 0) * 1_000L).coerceIn(0, MAX_WAIT_MILLIS)
        val state = if (delayMillis > 0) {
            val notBefore = startedAt + delayMillis - LOGIN_DELAY_SLACK_MILLIS
            Pop3State(server, notBefore = notBefore, waitSetAt = startedAt)
        } else {
            Pop3State(server)
        }
        states.save(accountId, state)
        return SyncResult.Ok(if (reset) 0 else newUidls(known, listing.values).size)
    }

    private suspend fun intervalMinutes(accountId: String) =
        when (accounts.schedules().firstOrNull { it.id == accountId }?.mode) {
            SyncMode.EVERY_15 -> 15
            SyncMode.EVERY_30 -> 30
            SyncMode.EVERY_60 -> 60
            // POP3 has no instant mode, and a manual account backs off like the fastest.
            SyncMode.EVERY_5, SyncMode.INSTANT, SyncMode.MANUAL, null -> 5
        }
}
