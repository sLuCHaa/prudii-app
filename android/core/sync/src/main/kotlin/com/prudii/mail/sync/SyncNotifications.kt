package com.prudii.mail.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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

internal const val LOGIN_CHANNEL = "login"
private const val LOGIN_NOTIFICATION_ID = 3

/** Tells the user, once for each account, that a login is needed. Tag `login:<id>`. */
class LoginNotifier(
    context: Context,
    private val title: (accountId: String) -> String?,
    private val open: (accountId: String) -> PendingIntent,
) {
    private val context = context.applicationContext ?: context

    fun show(accountId: String) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(
                NotificationChannel(
                    LOGIN_CHANNEL, context.getString(R.string.login_channel_name), NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
            // The lock screen shows the public version only: no account name.
            val public = Notification.Builder(context, LOGIN_CHANNEL)
                .setSmallIcon(R.drawable.ic_sync_mail)
                .setContentTitle(context.getString(R.string.login_needed_public))
                .build()
            val notification = Notification.Builder(context, LOGIN_CHANNEL)
                .setSmallIcon(R.drawable.ic_sync_mail)
                .setContentTitle(context.getString(R.string.login_needed_title))
                .setContentText(title(accountId))
                .setContentIntent(open(accountId))
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .build()
            manager.notify(tag(accountId), LOGIN_NOTIFICATION_ID, notification)
        } catch (_: RuntimeException) {
            // No permission or no notification service: the band in the mail list stays.
        }
    }

    fun cancel(accountId: String) {
        try {
            context.getSystemService(NotificationManager::class.java).cancel(tag(accountId), LOGIN_NOTIFICATION_ID)
        } catch (_: RuntimeException) {
        }
    }

    private fun tag(accountId: String) = "login:$accountId"
}
