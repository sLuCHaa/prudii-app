package com.prudii.mail.mail.graph

import android.content.Context
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow

const val OUTLOOK_IMAP_HOST = "outlook.office365.com"

private const val FAILURES_ALLOWED = 3
private const val HOUR_MILLIS = 3_600_000L
private const val NETWORK_WAIT_MILLIS = HOUR_MILLIS
private const val DAY_WAIT_MILLIS = 24 * HOUR_MILLIS

/**
 * Rings for new mail only. Never asks for a login, because the account works without it:
 * mail comes over Graph. Every failed attempt without [IdleEvent.Ready] counts; the third in a
 * row ends in [IdleEvent.NotSupported], and [state] says when to try again.
 */
class OutlookBell(
    private val client: ImapClient,
    private val state: BellState,
    private val clock: () -> Long,
) : ImapClient by client {
    private class Streak(var failures: Int = 0, var onlyNetwork: Boolean = true)

    /** Only in memory, by account. */
    private val streaks = HashMap<String, Streak>()

    override fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit>,
    ): Flow<IdleEvent> {
        val auth = config.auth as? ImapAuth.OAuth
        if (config.host != OUTLOOK_IMAP_HOST || auth == null) {
            return client.idle(config, refreshMillis, renew)
        }
        return channelFlow {
            var ready = false
            var end: IdleEvent? = null
            client.idle(config, refreshMillis, renew).collect { event ->
                when (event) {
                    IdleEvent.Ready -> {
                        ready = true
                        reset(auth.accountId)
                        send(event)
                    }
                    IdleEvent.Changed, IdleEvent.Unchanged -> send(event)
                    else -> end = event
                }
            }
            end?.let { send(ended(auth.accountId, ready, it)) }
        }
    }

    private fun ended(accountId: String, ready: Boolean, end: IdleEvent): IdleEvent {
        when (end) {
            IdleEvent.NotSupported -> {
                reset(accountId)
                state.scheduleRetry(accountId, clock() + DAY_WAIT_MILLIS)
                return end
            }
            // A connection that worked and was lost is no failure of the bell.
            is IdleEvent.Lost -> if (ready) return end
            else -> Unit
        }
        val network = (end as? IdleEvent.Lost)?.trouble == ConnectionTrouble.UNREACHABLE
        val streak = synchronized(streaks) { streaks.getOrPut(accountId) { Streak() } }
        val last = synchronized(streak) {
            streak.failures++
            streak.onlyNetwork = streak.onlyNetwork && network
            if (streak.failures >= FAILURES_ALLOWED) streak.onlyNetwork else null
        }
        if (last == null) return if (end == IdleEvent.NeedsLogin) IdleEvent.Lost(0) else end
        reset(accountId)
        state.scheduleRetry(accountId, clock() + if (last) NETWORK_WAIT_MILLIS else DAY_WAIT_MILLIS)
        return IdleEvent.NotSupported
    }

    private fun reset(accountId: String) {
        synchronized(streaks) { streaks.remove(accountId) }
    }
}

/** When the bell may try again after giving up. Only times are stored, never tokens or addresses. */
class BellState(context: Context) {
    private val prefs = context.getSharedPreferences("outlook-bell", Context.MODE_PRIVATE)

    /** True once if the wait is over, then cleared. */
    @Synchronized
    fun retryDue(accountId: String, now: Long): Boolean {
        val at = prefs.getLong(key(accountId), -1)
        if (at < 0 || now < at) return false
        prefs.edit().remove(key(accountId)).apply()
        return true
    }

    @Synchronized
    fun forget(accountId: String) {
        prefs.edit().remove(key(accountId)).apply()
    }

    @Synchronized
    internal fun scheduleRetry(accountId: String, at: Long) {
        prefs.edit().putLong(key(accountId), at).apply()
    }

    private fun key(id: String) = "retry:$id"
}
