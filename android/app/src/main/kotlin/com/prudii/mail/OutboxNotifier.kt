package com.prudii.mail

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.asks
import com.prudii.mail.data.db.OutboxState

/**
 * Tells about mails that were not sent or whose arrival is unclear. One note for each account, channel `outbox`, ID 4, tag
 * `outbox:<accountId>`; it opens the outbox. It shows only while the app is not open, once for each mail and state (what was
 * told is remembered in [AppSettings], so a note the user swiped away stays away), and goes when nothing is open any more.
 * The texts hold a count and the name the user gave the account, never an address or a subject. Never throws.
 */
class OutboxNotifier(
    context: Context,
    private val settings: AppSettings,
    private val title: (accountId: String) -> String?,
) {
    private val context = context.applicationContext ?: context
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)

    /** [items] is the whole outbox; [now] decides which unclear mails the user is asked about. */
    fun update(items: List<OutboxItem>, now: Long, appOpen: Boolean) {
        try {
            val byAccount = items.groupBy { it.mail.accountId }
            // Notes of accounts with nothing open any more go; so does what was remembered of them.
            val shown = manager.activeNotifications.filter { it.id == NOTE_ID && it.tag?.startsWith(PREFIX) == true }
            for (note in shown) {
                val id = note.tag!!.removePrefix(PREFIX)
                if (byAccount[id].orEmpty().none { it.open(now) }) forget(id)
            }
            for ((id, mails) in byAccount) update(id, mails, now, appOpen)
        } catch (_: RuntimeException) {
            // No permission or no notification service: the outbox screen still shows everything.
        }
    }

    private fun OutboxItem.open(now: Long) = mail.state == OutboxState.FAILED || asks(now)

    private fun update(accountId: String, mails: List<OutboxItem>, now: Long, appOpen: Boolean) {
        val failed = mails.filter { it.mail.state == OutboxState.FAILED }
        val unclear = mails.filter { it.mail.state != OutboxState.FAILED && it.asks(now) }
        val keys = (failed + unclear).map { "${it.mail.id}:${it.mail.state}:${it.mail.changedAt}" }.toSet()
        if (keys.isEmpty()) {
            forget(accountId)
            return
        }
        if (appOpen) return
        val told = settings.outboxTold(accountId)
        val fresh = keys - told
        val active = manager.activeNotifications.any { it.id == NOTE_ID && it.tag == tag(accountId) }
        if (fresh.isEmpty()) {
            settings.setOutboxTold(accountId, told.intersect(keys))
            // The counts may have changed: a note that is on screen follows, without a new sound.
            if (active) post(accountId, failed.size, unclear.size, alert = false)
            return
        }
        if (!manager.areNotificationsEnabled()) return
        post(accountId, failed.size, unclear.size, alert = true)
        settings.setOutboxTold(accountId, keys)
    }

    /** The note and what was told about the account are gone (the account is deleted, or nothing is open). */
    fun forget(accountId: String) {
        try {
            manager.cancel(tag(accountId), NOTE_ID)
        } catch (_: RuntimeException) {
        }
        settings.setOutboxTold(accountId, emptySet())
    }

    private fun post(accountId: String, failed: Int, unclear: Int, alert: Boolean) {
        val res = context.resources
        val failedText = if (failed > 0) res.getQuantityString(R.plurals.outbox_failed, failed, failed) else null
        val unclearText = if (unclear > 0) res.getQuantityString(R.plurals.outbox_unclear, unclear, unclear) else null
        val headline = failedText ?: unclearText.orEmpty()
        // The name the user gave; a login or an address that stands in for a missing name is not shown.
        val name = title(accountId)?.trim().orEmpty().takeIf { it.isNotEmpty() && '@' !in it }
            ?: context.getString(R.string.outbox_channel_name)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.outbox_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
        )
        // The lock screen shows the count only, no account name.
        val public = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setContentTitle(headline)
            .build()
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setContentTitle(headline)
            .setContentText(name)
            .setStyle(Notification.BigTextStyle().bigText(listOfNotNull(failedText, unclearText, name).joinToString("\n")))
            .setContentIntent(openOutboxIntent(context, accountId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setCategory(Notification.CATEGORY_ERROR)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .addExtras(Bundle().apply { putString(ACCOUNT, accountId) })
            .build()
        manager.notify(tag(accountId), NOTE_ID, notification)
    }

    private fun tag(accountId: String) = "$PREFIX$accountId"

    private companion object {
        const val CHANNEL = "outbox"
        const val NOTE_ID = 4
        const val PREFIX = "outbox:"
        const val ACCOUNT = "prudii.account"
    }
}
