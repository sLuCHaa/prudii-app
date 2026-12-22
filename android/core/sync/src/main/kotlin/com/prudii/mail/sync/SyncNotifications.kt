package com.prudii.mail.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.StringRes

internal const val BURST_NOTIFICATION_ID = 1
internal const val INSTANT_NOTIFICATION_ID = 2

internal fun Context.burstNotification() =
    quietNotification("sync", R.string.sync_channel_name, R.string.sync_running_title)

/** On its own channel, so that the user can hide it and still see the other one. */
internal fun Context.instantNotification() =
    quietNotification("instant", R.string.instant_channel_name, R.string.instant_waiting_title)

private fun Context.quietNotification(
    channelId: String,
    @StringRes channelName: Int,
    @StringRes title: Int,
): Notification {
    val channel =
        NotificationChannel(channelId, getString(channelName), NotificationManager.IMPORTANCE_LOW)
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    return Notification.Builder(this, channelId)
        .setSmallIcon(R.drawable.ic_sync_mail)
        .setContentTitle(getString(title))
        .setOngoing(true)
        .build()
}
