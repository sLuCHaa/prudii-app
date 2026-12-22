package com.prudii.mail.sync

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The one alarm for renewing and reconnecting all IDLE connections, apart from the sync alarm. */
internal class InstantAlarm(private val context: Context) {
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val operation = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, InstantAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    // Connections only exist with the battery exemption, which allows exact alarms.
    @SuppressLint("MissingPermission", "ScheduleExactAlarm")
    fun set(elapsedMillis: Long?) {
        if (elapsedMillis == null) {
            alarmManager.cancel(operation)
            return
        }
        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        try {
            alarmManager.setExactAndAllowWhileIdle(type, elapsedMillis, operation)
        } catch (_: SecurityException) {
            // The exemption was just withdrawn.
            alarmManager.setAndAllowWhileIdle(type, elapsedMillis, operation)
        }
    }
}

class InstantAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val core = context.syncCore ?: return
        val service = core.instantSync?.service
        if (service != null) {
            service.wake()
        } else {
            // The system ended the service. The plan starts it again if it is still wanted.
            rescheduleAsync(core, reschedule = { core.scheduler.reschedule() })
        }
    }
}
