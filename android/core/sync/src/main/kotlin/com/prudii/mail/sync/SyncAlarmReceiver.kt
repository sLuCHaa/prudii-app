package com.prudii.mail.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.launch

/** Arms the next alarm first, then hands over to [InstantSyncService] or [SyncBurstService]. */
class SyncAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val core = context.syncCore ?: return
        val app = context.applicationContext
        val service = Intent(app, SyncBurstService::class.java)
        WakeHandover.hold(app, service)
        rescheduleAsync(
            core,
            reschedule = { core.scheduler.rescheduleBeforeSync(DUE_TOLERANCE_MILLIS) },
            afterwards = { startBurst(app, service, core) },
        )
    }

    private fun startBurst(app: Context, service: Intent, core: SyncCore) {
        // A service that is just starting or stopping does not accept it.
        if (core.instantSync?.service?.fetchDue() == true) {
            WakeHandover.release(service)
            return
        }
        try {
            app.startForegroundService(service)
        } catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
            onRefused(service, core, e)
        } catch (e: SecurityException) {
            onRefused(service, core, e)
        }
    }

    /** The next alarm is armed already, and the watchdog fetches what is due. */
    private fun onRefused(service: Intent, core: SyncCore, cause: Exception) {
        Log.w(TAG, "Sync service refused: ${cause.javaClass.simpleName}")
        // On its own: the store may hang, and the broadcast must end in time.
        core.scope.launch { core.logRefusedStart(SyncTrigger.ALARM) }
        WakeHandover.release(service)
    }
}
