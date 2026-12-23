package com.prudii.mail.sync

import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.IdleSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Only safety nets: both locks are released as soon as the work ends. */
private const val CONNECT_WAKE_LIMIT_MILLIS = 90_000L
private const val FETCH_WAKE_LIMIT_MILLIS = RUN_LIMIT_MILLIS + 10_000L

/**
 * Keeps the IDLE connections of [SyncPlan.idleAccounts] and fetches due accounts itself.
 * Runs as long as the plan wants it. The device may sleep while the connections wait.
 */
class InstantSyncService : Service() {
    /** Everything that belongs to the running service; null before the first start. */
    @Volatile
    private var running: Running? = null

    @Volatile
    private var latestStartId = 0

    internal val wakeLocks: List<PowerManager.WakeLock>
        get() = running?.let { listOf(it.connectLock, it.fetchLock) }.orEmpty()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val core = syncCore
        val sync = core?.instantSync
        val inForeground = enterForeground(
            INSTANT_NOTIFICATION_ID,
            instantNotification(),
            ForegroundType.SPECIAL_USE,
        )
        if (core == null || sync == null || !inForeground) {
            stopSelf()
            return START_NOT_STICKY
        }
        val new = if (running == null) Running(core, sync) else null
        // Before the service is published, so that whoever finds it can use it.
        if (new != null) running = new
        // Also after a start that arrived while the service was about to stop.
        sync.service = this
        new?.start()
        // The intent is not needed: after a restart by the system the plan is made anew.
        return START_STICKY
    }

    override fun onDestroy() {
        running?.end()
        super.onDestroy()
    }

    /** For [InstantAlarmReceiver]. */
    internal fun wake() {
        running?.let { it.post { it.connections.wake() } }
    }

    /** Takes over the due accounts from the sync alarm. False if the service cannot do it now. */
    internal fun fetchDue(): Boolean = running?.fetchDue() == true

    private inner class Running(private val core: SyncCore, private val sync: InstantSync) : IdleHost {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val scope = CoroutineScope(SupervisorJob() + core.dispatcher.limitedParallelism(1))
        private val alarm = InstantAlarm(this@InstantSyncService)
        private val connectivity = getSystemService(ConnectivityManager::class.java)
        private val lockGuard = Any()

        /** Makes accepting a request and stopping exclude each other. Taken before other locks. */
        private val admission = Any()

        /** Guarded by [admission]. */
        private var closed = false

        // These three are guarded by lockGuard.
        private var postedActions = 0
        private var connecting = false
        private var ended = false

        val connectLock = newWakeLock("prudii:connect")
        val fetchLock = newWakeLock("prudii:instant-fetch")
        val connections =
            IdleConnections(scope, sync.client, sync.configs, this, SystemClock::elapsedRealtime)

        // On the plain dispatcher: a blocked syncer must not hold up the connections.
        private val fetchScope = CoroutineScope(SupervisorJob() + core.dispatcher)
        val queue = FetchQueue(fetchScope, core.runner, ::stayAwakeForFetch) { post(::stopIfUnwanted) }

        private val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = post { connections.networkAvailable(network) }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                scope.launch {
                    val word = networkWordOf(capabilities)
                    if (word != this@Running.network) {
                        this@Running.network = word
                        applyIdle()
                    }
                }
            }

            override fun onLost(network: Network) = post { connections.networkLost() }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = post {
                if (blocked) connections.networkLost() else connections.networkAvailable(network)
            }
        }

        fun start() {
            scope.launch {
                sync.latest.filterNotNull().collect { update ->
                    val plan = update.plan
                    idleWanted = if (plan.runService) plan.idleAccounts else emptySet()
                    applyIdle()
                    stopIfUnwanted()
                }
            }
            if (sync.latest.value == null) {
                core.scheduler.armProvisionalAlarm()
                scope.launch { guarded("Plan") { core.scheduler.reschedule() } }
            }
            watchNetwork()
        }

        /** The accounts the plan wants IDLE for, before the Wi-Fi-only rule. Only on the connections' thread. */
        private var idleWanted: Set<String> = emptySet()

        /** The kind of the default network, as [networkWordOf]. Only on the connections' thread. */
        private var network = "wifi"

        /** "Instantly" follows the network: on mobile data a Wi-Fi-only account lets go, on Wi-Fi it connects again. */
        private suspend fun applyIdle() {
            val schedules = try {
                core.accounts.schedules()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            connections.setAccounts(idleFor(idleWanted, schedules, network))
        }

        private fun watchNetwork() {
            network = networkWordOf(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
            try {
                // Without a network there is no first callback.
                if (connectivity.activeNetwork == null) post { connections.networkLost() }
                connectivity.registerDefaultNetworkCallback(networkCallback)
            } catch (e: RuntimeException) {
                // Reconnecting then relies on the alarm.
                post { connections.networkAvailable(Unit) }
                Log.w(TAG, "Network not watched: ${e.javaClass.simpleName}")
            }
        }

        /** Runs [action] with the connections' thread and keeps the device awake until then. */
        fun post(action: () -> Unit) {
            synchronized(lockGuard) {
                postedActions++
                updateConnectLock()
            }
            scope.launch {
                try {
                    action()
                } finally {
                    synchronized(lockGuard) {
                        postedActions--
                        updateConnectLock()
                    }
                }
            }
        }

        fun fetchDue(): Boolean = synchronized(admission) {
            val accepted = !closed && sync.service === this@InstantSyncService
            if (accepted) queue.fetchDue()
            accepted
        }

        override fun fetch(accountId: String) = queue.fetch(accountId)

        override fun wakeAt(elapsedMillis: Long?) = alarm.set(elapsedMillis)

        override fun stayAwake(on: Boolean) = synchronized(lockGuard) {
            connecting = on
            updateConnectLock()
        }

        private fun updateConnectLock() {
            if (!ended && (connecting || postedActions > 0)) {
                connectLock.acquire(CONNECT_WAKE_LIMIT_MILLIS)
            } else if (connectLock.isHeld) {
                connectLock.release()
            }
        }

        private fun stayAwakeForFetch(on: Boolean) = synchronized(lockGuard) {
            if (on && !ended) {
                fetchLock.acquire(FETCH_WAKE_LIMIT_MILLIS)
            } else if (fetchLock.isHeld) {
                fetchLock.release()
            }
        }

        override fun dropped(accountId: String) {
            core.scope.launch {
                guarded("Drop") {
                    val kind = core.accounts.schedules().find { it.id == accountId }?.kind ?: return@guarded
                    core.log.record(kind, SyncWord.IDLE_LOST)
                }
            }
        }

        override fun note(accountId: String, word: String, durationMillis: Long) {
            core.scope.launch {
                guarded("Note") {
                    val kind = core.accounts.schedules().find { it.id == accountId }?.kind ?: return@guarded
                    core.log.record(kind, word, durationMillis)
                }
            }
        }

        override fun loginVersion(accountId: String) = core.pauses.loginVersion(accountId)

        // Both outlive the connection, which the new plan ends.
        override fun notSupported(accountId: String, loginVersion: Int) = change {
            // Otherwise it is about the server the account had before.
            if (loginVersion == core.pauses.loginVersion(accountId)) {
                core.accounts.setIdle(accountId, IdleSupport.NO)
                // Only the Outlook bell gives up on its own; plain IMAP just has no IDLE.
                val kind = core.accounts.schedules().find { it.id == accountId }?.kind
                if (kind == AccountKind.OUTLOOK) core.log.record(kind, SyncWord.BELL_OFF)
            }
        }

        override fun loginRejected(accountId: String, loginVersion: Int) = change {
            core.pauses.pauseForLogin(accountId, loginVersion)
        }

        private fun change(action: suspend () -> Unit) {
            core.scope.launch {
                guarded("Account") {
                    action()
                    core.scheduler.reschedule()
                }
            }
        }

        private suspend fun guarded(what: String, action: suspend () -> Unit) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$what not updated: ${e.javaClass.simpleName}")
            }
        }

        private fun stopIfUnwanted(): Unit = synchronized(admission) {
            fun needed() = sync.latest.value?.plan?.runService != false || queue.isBusy
            if (needed()) return@synchronized
            // Read first: a start that arrives after the clearing must survive the stop.
            val startId = latestStartId
            // Cleared first, so that a new plan from now on starts the service again.
            sync.service = null
            if (needed()) {
                sync.service = this@InstantSyncService
            } else {
                // Does nothing if another start is on its way.
                stopSelf(startId)
            }
        }

        fun end() {
            synchronized(admission) {
                closed = true
                if (sync.service === this@InstantSyncService) sync.service = null
            }
            try {
                connectivity.unregisterNetworkCallback(networkCallback)
            } catch (_: IllegalArgumentException) {
                // It was never registered.
            }
            scope.cancel()
            fetchScope.cancel()
            synchronized(lockGuard) {
                ended = true
                for (lock in listOf(connectLock, fetchLock)) if (lock.isHeld) lock.release()
            }
        }
    }

    private fun newWakeLock(name: String) = getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, name)
        .apply { setReferenceCounted(false) }
}

/**
 * The accounts that keep an IDLE connection on [network] (as [networkWordOf]): on mobile data not the Wi-Fi-only ones.
 * Nothing else changes; the battery rules of the plan stay as they are.
 */
internal fun idleFor(wanted: Set<String>, schedules: List<AccountSchedule>, network: String): Set<String> {
    if (network != "mobile") return wanted
    val wifiOnly = schedules.filter { it.wifiOnly }.mapTo(mutableSetOf()) { it.id }
    return wanted - wifiOnly
}
