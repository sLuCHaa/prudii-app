package com.prudii.mail.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Arms the next alarm first, then hands over to [SyncBurstService]. */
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

    private suspend fun startBurst(app: Context, service: Intent, core: SyncCore) {
        try {
            app.startForegroundService(service)
        } catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
            onRefused(service, core, e)
        } catch (e: SecurityException) {
            onRefused(service, core, e)
        }
    }

    /** The next alarm is armed already, and the watchdog fetches what is due. */
    private suspend fun onRefused(service: Intent, core: SyncCore, cause: Exception) {
        Log.w(TAG, "Sync service refused: ${cause.javaClass.simpleName}")
        core.logRefusedStart(SyncTrigger.ALARM)
        WakeHandover.release(service)
    }
}
