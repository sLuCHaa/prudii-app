package com.prudii.mail.sync

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

private const val MINUTE_MILLIS = 60_000L
private const val PAUSE_MIN_MINUTES = 60

/** Samsung puts apps to sleep on its own, unless they are on the "never sleeping" list. */
object SamsungBattery {
    fun isSamsung(manufacturer: String = Build.MANUFACTURER): Boolean =
        manufacturer.equals("samsung", ignoreCase = true)

    /** The list itself, as documented by Samsung. May not be startable: then [fallbackIntent]. */
    fun neverSleepingIntent(): Intent =
        Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY")
            .setPackage("com.samsung.android.lool")
            .putExtra("activity_type", 2)

    fun fallbackIntent(packageName: String): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null),
    )
}

/** Whether the gap since the last run is over three intervals and over an hour. */
fun wasPaused(lastRunAt: Long, now: Long, intervalMinutes: Int): Boolean =
    now - lastRunAt > maxOf(3 * intervalMinutes, PAUSE_MIN_MINUTES) * MINUTE_MILLIS
