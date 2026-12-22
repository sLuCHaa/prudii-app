package com.prudii.mail.sync

import android.content.Context
import android.content.Intent
import android.util.Log
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfigLookup
import kotlinx.coroutines.flow.MutableStateFlow

/** Starts [InstantSyncService] when the plan wants it, and tells it about every new plan. */
class InstantSync(
    context: Context,
    internal val client: ImapClient,
    internal val configs: ImapConfigLookup,
) : InstantServiceControl {
    private val appContext = context.applicationContext

    /** Null until the first plan of this process. */
    internal val plan = MutableStateFlow<SyncPlan?>(null)

    /** Null while the service does not run or is about to stop. */
    @Volatile
    internal var service: InstantSyncService? = null

    override fun update(plan: SyncPlan) {
        // In this order: a service about to stop clears itself first and then reads the plan.
        this.plan.value = plan
        if (!plan.runService || service != null) return
        try {
            appContext.startForegroundService(Intent(appContext, InstantSyncService::class.java))
        } catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
            onRefused(e)
        } catch (e: SecurityException) {
            onRefused(e)
        }
    }

    /** The next plan tries again, at the latest the one of the watchdog. */
    private fun onRefused(cause: Exception) {
        Log.w(TAG, "Instant service refused: ${cause.javaClass.simpleName}")
    }
}

internal val SyncCore.instantSync: InstantSync? get() = instantService as? InstantSync
