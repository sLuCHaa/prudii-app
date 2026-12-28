package com.prudii.mail.sync

import android.content.Context
import android.content.Intent
import android.util.Log
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.MailSyncer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Implemented by the Application. Android creates receivers, services and workers itself,
 * so they look up their dependencies here. Without it they end without doing anything.
 */
interface SyncCoreProvider {
    /** Must always be the same instance: it guards against parallel runs. */
    val syncCore: SyncCore
}

internal val Context.syncCore: SyncCore?
    get() = (applicationContext as? SyncCoreProvider)?.syncCore

/** The sync objects of this process, wired together. */
class SyncCore(
    context: Context,
    internal val accounts: AccountStore,
    syncer: MailSyncer,
    internal val instantService: InstantServiceControl = InstantServiceControl {},
    internal val clock: () -> Long = System::currentTimeMillis,
    /** Must allow blocking calls. */
    internal val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    val log: SyncLog = SyncLog(context, clock),
    val pauses: SyncPauseStore = SyncPauseStore(context, clock),
    val settings: SyncSettings = SyncSettings(context),
) {
    private val appContext = context.applicationContext
    private val snapshots = SyncSnapshotReader(appContext, accounts, pauses, settings, clock)

    /** For work that outlives a receiver's callback. */
    internal val scope = CoroutineScope(SupervisorJob() + dispatcher)

    val scheduler = SyncScheduler(appContext, snapshots, instantService, clock)
    val runner = SyncRunner(appContext, accounts, syncer, scheduler, pauses, log, clock, settings)

    fun deviceState(): DeviceState = snapshots.deviceState()

    /**
     * Since when Prudii was kept from fetching: an account had to wait for much longer than its
     * interval. Null if none had to. Ask before [SyncScheduler.reschedule]. Time before
     * [ignoreBefore] (epoch millis) does not count, for instance while the device was switched off.
     */
    suspend fun pausedSince(ignoreBefore: Long): Long? = snapshots.pausedSince(ignoreBefore)

    private val holds = MutableStateFlow(0)

    /** Fetches that want [SyncBurstService] up; it ends when this is back to zero. */
    internal val holdCount: StateFlow<Int> = holds

    /**
     * Runs [block], a fetch that was started on the screen or by hand, with a short foreground
     * service around it, so that Android does not end the process when the app is left. If Android
     * refuses the service, [block] runs as it did before. The service ends right after [block].
     */
    suspend fun <T> keepAlive(block: suspend () -> T): T {
        holds.update { it + 1 }
        try {
            appContext.startForegroundService(Intent(appContext, SyncBurstService::class.java).setAction(ACTION_HOLD))
        } catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
            Log.w(TAG, "Hold service refused: ${e.javaClass.simpleName}")
        } catch (e: SecurityException) {
            Log.w(TAG, "Hold service refused: ${e.javaClass.simpleName}")
        }
        try {
            return block()
        } finally {
            holds.update { it - 1 }
        }
    }

    /** Logs that Android refused the service, once for each account that had to wait for it. */
    internal suspend fun logRefusedStart(trigger: String) {
        try {
            val now = clock()
            val conditions = appContext.deviceConditions()
            for (account in snapshots.read().due(DUE_TOLERANCE_MILLIS)) {
                log.add(
                    SyncLogEntry(
                        account.kind, account.plannedAt, now, now, trigger,
                        conditions.doze, conditions.bucket, conditions.network, SyncWord.REFUSED,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Refused start not logged: ${e.javaClass.simpleName}")
        }
    }
}
