package com.prudii.mail.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

internal const val BURST_NOTIFICATION_ID = 1
private const val SYNC_CHANNEL = "sync"

internal fun Context.burstNotification(): Notification {
    val channel = NotificationChannel(
        SYNC_CHANNEL,
        getString(R.string.sync_channel_name),
        NotificationManager.IMPORTANCE_LOW,
    )
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    return Notification.Builder(this, SYNC_CHANNEL)
        .setSmallIcon(R.drawable.ic_sync_mail)
        .setContentTitle(getString(R.string.sync_running_title))
        .setOngoing(true)
        .build()
}
