package com.prudii.mail.sync

import android.util.Log
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfigLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Mobile networks often drop quiet connections after about 30 minutes. */
private const val MAX_REFRESH_MINUTES = 25
private const val MIN_REFRESH_MINUTES = 5
private const val EARLY_DROPS_ALLOWED = 1
private const val MINUTE_MILLIS = 60_000L

/** The alarm comes before the client's own timer, so that one wake-up renews all connections. */
private const val ALARM_LEAD_MILLIS = 30_000L

/** After this time a lost connection counts as having worked. */
private const val STABLE_MILLIS = 5 * MINUTE_MILLIS

/** Minutes until IDLE is renewed; shorter if the network drops quiet connections earlier. */
fun nextRefresh(currentMinutes: Int, earlyDrops: Int): Int =
    if (earlyDrops > EARLY_DROPS_ALLOWED) maxOf(currentMinutes / 2, MIN_REFRESH_MINUTES) else currentMinutes

/** Wait before reconnect number [attempt], counted from 1. */
fun backoffSeconds(attempt: Int): Int = when {
    attempt <= 1 -> 30
    attempt == 2 -> 60
    attempt == 3 -> 120
    else -> 300
}

/** For reading the settings of an account, while the device is kept awake. */
private const val LOOKUP_LIMIT_MILLIS = 30_000L

/** What the connections need from the service. No call may block for long. */
internal interface IdleHost {
    /** Asks for a fetch of the account. */
    fun fetch(accountId: String)

    /** The one time, in elapsed millis, at which [IdleConnections.wake] must be called. */
    fun wakeAt(elapsedMillis: Long?)

    /** Whether the device must stay awake for the connections. May repeat. */
    fun stayAwake(on: Boolean)

    /** A connection that had reported ready was lost. */
    fun dropped(accountId: String)

    /** For the sync log: [word] is a [SyncWord], [durationMillis] how long the thing had lasted. */
    fun note(accountId: String, word: String, durationMillis: Long = 0) = Unit

    fun loginVersion(accountId: String): Int
    fun notSupported(accountId: String, loginVersion: Int)
    fun loginRejected(accountId: String, loginVersion: Int)
}

/**
 * One IDLE connection for each account. Everything here, and [scope], must run on one thread
 * at a time. Waits are never coroutine delays, because those stand still while the device
 * sleeps: they all go through [IdleHost.wakeAt].
 */
internal class IdleConnections(
    private val scope: CoroutineScope,
    private val client: ImapClient,
    private val configs: ImapConfigLookup,
    private val host: IdleHost,
    private val elapsedMillis: () -> Long,
) {
    private enum class State {
        CONNECTING,
        READY,

        /** Connected again at [Entry.retryAt], or without one at the next refresh or network. */
        WAITING,

        /** Until the account leaves the plan or gets a new login. */
        STOPPED,
    }

    private class Entry(val id: String, val loginVersion: Int) {
        var state = State.WAITING
        var job: Job? = null

        /** Connecting or renewing, which takes seconds. */
        var busy = false
        var retryAt: Long? = null
        var attempt = 0
        var earlyDrops = 0
        var refreshMinutes = MAX_REFRESH_MINUTES
    }

    private val entries = linkedMapOf<String, Entry>()
    private val renewals =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var refreshAt: Long? = null

    /** The last default network, also while there is none. */
    private var lastNetwork: Any? = null
    private var online = true

    /** Connections of accounts that stay are left alone, unless their login changed. */
    fun setAccounts(ids: Set<String>) {
        for (id in entries.keys - ids) disconnect(entries.remove(id))
        for (id in ids) {
            val version = host.loginVersion(id)
            val old = entries[id]
            if (old?.loginVersion == version) continue
            disconnect(old)
            entries[id] = Entry(id, version).also(::connect)
        }
        update()
    }

    /** Call this when the time given to [IdleHost.wakeAt] has come; earlier does no harm. */
    fun wake() {
        val now = elapsedMillis()
        val refresh = refreshAt?.let { it <= now } == true
        for (entry in entries.values) {
            when (entry.state) {
                State.WAITING -> {
                    val due = entry.retryAt?.let { it <= now } ?: refresh
                    if (due) connect(entry)
                }
                State.READY -> if (refresh) entry.busy = true
                // Far longer than connecting may take, so something hangs.
                State.CONNECTING -> if (refresh) connect(entry)
                State.STOPPED -> Unit
            }
        }
        if (refresh) {
            refreshAt = null
            renewals.tryEmit(Unit)
        }
        update()
    }

    /** May be called again for the same network. [network] only has to support equals. */
    fun networkAvailable(network: Any) {
        // The connections made before the first report belong to that network already.
        val changed = lastNetwork != null && lastNetwork != network
        lastNetwork = network
        online = true
        for (entry in entries.values) {
            if (entry.state == State.STOPPED) continue
            if (changed) {
                entry.attempt = 0
                entry.earlyDrops = 0
                entry.refreshMinutes = MAX_REFRESH_MINUTES
            }
            if (changed || entry.state == State.WAITING) connect(entry)
        }
        update()
    }

    /** Without a network, retries would only cost battery. */
    fun networkLost() {
        online = false
        for (entry in entries.values) entry.retryAt = null
        update()
    }

    private fun connect(entry: Entry) {
        entry.job?.cancel()
        entry.state = State.CONNECTING
        entry.busy = true
        entry.retryAt = null
        entry.job = scope.launch {
            val end = try {
                listen(entry)
            } catch (e: Exception) {
                ensureActive()
                // Only the type: messages may contain addresses or server replies.
                Log.w(TAG, "IDLE failed: ${e.javaClass.simpleName}")
                IdleEvent.Lost(0)
            }
            ensureActive()
            onEnd(entry, end)
            update()
        }
    }

    /** Null if the account has no settings yet. */
    private suspend fun listen(entry: Entry): IdleEvent? {
        // A timeout counts as a lost connection.
        val config = withTimeout(LOOKUP_LIMIT_MILLIS) { configs.config(entry.id) } ?: return null
        var end: IdleEvent = IdleEvent.Lost(0)
        client.idle(config, { entry.refreshMinutes * MINUTE_MILLIS }, renewals).collect { event ->
            when (event) {
                IdleEvent.Ready -> onReady(entry)
                IdleEvent.Changed -> {
                    host.note(entry.id, SyncWord.IDLE_NEW)
                    host.fetch(entry.id)
                }
                IdleEvent.Unchanged -> host.note(entry.id, SyncWord.IDLE_NOT_NEW)
                else -> end = event
            }
        }
        return end
    }

    private fun onReady(entry: Entry) {
        if (entry.state == State.READY) {
            // Renewed: the connection survived the whole wait.
            entry.earlyDrops = 0
        } else {
            host.note(entry.id, SyncWord.IDLE_READY)
            entry.state = State.READY
            // Mails from the time without a connection.
            host.fetch(entry.id)
        }
        entry.busy = false
        update()
    }

    private fun onEnd(entry: Entry, end: IdleEvent?) {
        val wasReady = entry.state == State.READY
        entry.busy = false
        entry.state = State.WAITING
        when (end) {
            is IdleEvent.Lost -> {
                // Also when it never was ready, which the drop below does not show.
                host.note(entry.id, SyncWord.IDLE_DOWN, end.afterMillis)
                if (wasReady) {
                    host.dropped(entry.id)
                    countDrop(entry)
                }
                if (end.afterMillis >= STABLE_MILLIS) entry.attempt = 0
                entry.attempt++
                if (online) entry.retryAt = elapsedMillis() + backoffSeconds(entry.attempt) * 1_000L
                // Nothing rings while there is no connection, and an IDLE account has no alarm.
                if (!wasReady && online) host.fetch(entry.id)
            }
            IdleEvent.NotSupported -> {
                entry.state = State.STOPPED
                host.notSupported(entry.id, entry.loginVersion)
            }
            IdleEvent.NeedsLogin -> {
                entry.state = State.STOPPED
                host.loginRejected(entry.id, entry.loginVersion)
            }
            else -> Unit
        }
    }

    private fun countDrop(entry: Entry) {
        entry.earlyDrops++
        val refresh = nextRefresh(entry.refreshMinutes, entry.earlyDrops)
        if (entry.earlyDrops > EARLY_DROPS_ALLOWED) entry.earlyDrops = 0
        entry.refreshMinutes = refresh
    }

    private fun disconnect(entry: Entry?) {
        entry?.job?.cancel()
    }

    /** Tells the host the next wake-up time and whether to stay awake. */
    private fun update() {
        val active = entries.values.filter { it.state != State.STOPPED }
        val shortest = active.minOfOrNull { it.refreshMinutes }
        refreshAt = shortest?.let {
            val latest = elapsedMillis() + it * MINUTE_MILLIS - ALARM_LEAD_MILLIS
            minOf(refreshAt ?: latest, latest)
        }
        host.wakeAt((active.mapNotNull { it.retryAt } + listOfNotNull(refreshAt)).minOrNull())
        host.stayAwake(active.any { it.busy })
    }
}
