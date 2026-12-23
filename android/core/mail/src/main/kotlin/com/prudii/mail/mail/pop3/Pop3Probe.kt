package com.prudii.mail.mail.pop3

import android.annotation.SuppressLint
import android.content.Context

private const val MAX_BACKOFF_MINUTES = 60

/** A longer wait is not believed: it would come from a broken server or a changed clock. */
internal const val MAX_WAIT_MILLIS = 24 * 60 * 60_000L

/**
 * The runner counts its interval from just before the probe starts. Without this slack, an
 * interval equal to the server's LOGIN-DELAY would come too early every time.
 */
internal const val LOGIN_DELAY_SLACK_MILLIS = 5_000L

/** Doubles with every failure in a row, up to an hour. */
fun pop3BackoffMinutes(intervalMinutes: Int, failures: Int): Int =
    (intervalMinutes.toLong() shl failures.coerceIn(0, 10))
        .coerceAtMost(MAX_BACKOFF_MINUTES.toLong())
        .toInt()

/**
 * [knownUidls] is null until the first successful fetch. [notBefore] is epoch
 * millis, and so is [waitSetAt], the time at which that wait was set.
 */
data class Pop3State(
    val knownUidls: Set<String>? = null,
    val failures: Int = 0,
    val notBefore: Long = 0,
    val waitSetAt: Long = 0,
    /** UIDL -> failed fetches in a row. A mail with failures is fetched after all others; success clears it. */
    val fetchFailures: Map<String, Int> = emptyMap(),
    /** A match of stored mails with new UIDLs was cut short by its time budget and goes on in the next run. */
    val rematchActive: Boolean = false,
    /** The newest UIDL matched so far in that match; mails above it are new. */
    val rematchNewest: String? = null,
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
        // "uidl TAB count" per line; a UIDL has no tab.
        rematchActive = prefs.getBoolean(rematchKey(accountId), false),
        rematchNewest = prefs.getString(rematchNewestKey(accountId), null),
        fetchFailures = prefs.getString(fetchFailuresKey(accountId), null)?.lineSequence()?.mapNotNull {
            val at = it.lastIndexOf('\t')
            val count = if (at > 0) it.substring(at + 1).toIntOrNull() else null
            count?.let { c -> it.substring(0, at) to c }
        }?.toMap() ?: emptyMap(),
    )

    // commit, not apply: otherwise the same mails could count again after the process ended.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override suspend fun save(accountId: String, state: Pop3State) {
        prefs.edit()
            .putString(uidlsKey(accountId), state.knownUidls?.joinToString("\n"))
            .putInt(failuresKey(accountId), state.failures)
            .putLong(notBeforeKey(accountId), state.notBefore)
            .putLong(waitSetAtKey(accountId), state.waitSetAt)
            .putBoolean(rematchKey(accountId), state.rematchActive)
            .putString(rematchNewestKey(accountId), state.rematchNewest)
            .putString(
                fetchFailuresKey(accountId),
                state.fetchFailures.entries.joinToString("\n") { "${it.key}\t${it.value}" }.takeIf { it.isNotEmpty() },
            )
            .commit()
    }

    override suspend fun forget(accountId: String) = prefs.edit()
        .remove(uidlsKey(accountId))
        .remove(failuresKey(accountId))
        .remove(notBeforeKey(accountId))
        .remove(waitSetAtKey(accountId))
        .remove(fetchFailuresKey(accountId))
        .remove(rematchKey(accountId))
        .remove(rematchNewestKey(accountId))
        .apply()

    private fun uidlsKey(id: String) = "uidls:$id"
    private fun failuresKey(id: String) = "failures:$id"
    private fun notBeforeKey(id: String) = "notBefore:$id"
    private fun waitSetAtKey(id: String) = "waitSetAt:$id"
    private fun fetchFailuresKey(id: String) = "fetchFailures:$id"
    private fun rematchKey(id: String) = "rematch:$id"
    private fun rematchNewestKey(id: String) = "rematchNewest:$id"
}
