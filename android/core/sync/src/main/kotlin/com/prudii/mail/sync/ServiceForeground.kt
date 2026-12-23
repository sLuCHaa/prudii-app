package com.prudii.mail.sync

import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log

/** Types that Android knows since API 34. Older versions start without a type. */
internal enum class ForegroundType { SHORT, SPECIAL_USE }

/** False if Android refused; the armed alarm and the watchdog take over then. */
internal fun Service.enterForeground(id: Int, notification: Notification, type: ForegroundType): Boolean = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val androidType = when (type) {
            ForegroundType.SHORT -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            ForegroundType.SPECIAL_USE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
        startForeground(id, notification, androidType)
    } else {
        startForeground(id, notification)
    }
    true
} catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
    Log.w(TAG, "Foreground refused: ${e.javaClass.simpleName}")
    false
} catch (e: SecurityException) {
    Log.w(TAG, "Foreground refused: ${e.javaClass.simpleName}")
    false
}
