package com.prudii.mail

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle

data class NewMailNote(
    val id: Long,
    val fromName: String,
    val fromAddress: String,
    val subject: String,
    val preview: String,
    val receivedAt: Long,
    /** False if the account has no archive folder: the button is left out. */
    val canArchive: Boolean = true,
)

/** One channel for each account (`mail:<accountId>`), a note for each mail (tag `mail:<mailId>`), one summary (tag `mails:<accountId>`). */
class MailNotifier(context: Context, private val settings: AppSettings) {
    private val context = context.applicationContext ?: context
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)

    /** Never throws: a missing permission or service must not make a fetch look bad. */
    fun show(accountId: String, accountTitle: String, color: Int, mails: List<NewMailNote>) {
        if (mails.isEmpty()) return
        try {
            val manager = manager
            val details = settings.lockScreenDetails
            manager.createNotificationChannelGroup(NotificationChannelGroup(GROUP, context.getString(R.string.mail_group_name)))
            manager.createNotificationChannel(
                NotificationChannel(channel(accountId), accountTitle, NotificationManager.IMPORTANCE_DEFAULT).apply { group = GROUP },
            )
            val active = manager.activeNotifications
            val shownBefore = active.filter { it.isNoteOf(accountId) }
            val known = shownBefore.mapNotNull { it.tag?.removePrefix(NOTE)?.toLongOrNull() }.toSet()
            val summaryBefore = active.firstOrNull { it.tag == summaryTag(accountId) }
            val fresh = mails.filter { it.id !in known }
            // The newest ones only.
            val newest = mails.sortedWith(compareByDescending<NewMailNote> { it.receivedAt }.thenByDescending { it.id }).take(MAX_NOTES)
            val total = (summaryBefore?.notification?.extras?.getInt(COUNT, shownBefore.size) ?: shownBefore.size) + fresh.size
            val shownAfter = known + newest.map { it.id }
            val loud = fresh.isNotEmpty()
            val severalMails = total > 1 || shownAfter.size > 1
            newest.forEach { note ->
                val again = note.id in known
                manager.notify(
                    "$NOTE${note.id}", NOTE_ID,
                    note(accountId, color, note, details, onlyOnce = again, alone = !severalMails),
                )
            }
            // The oldest go if there are too many.
            val all = (shownBefore.filter { it.tag?.removePrefix(NOTE)?.toLongOrNull() !in newest.map { n -> n.id } }
                .map { it.notification.`when` to it.tag!! } + newest.map { it.receivedAt to "$NOTE${it.id}" })
                .sortedByDescending { it.first }
            all.drop(MAX_NOTES).forEach { manager.cancel(it.second, NOTE_ID) }
            val remaining = minOf(all.size, MAX_NOTES)
            if (severalMails && remaining > 0) {
                manager.notify(
                    summaryTag(accountId), SUMMARY_ID,
                    summary(accountId, accountTitle, color, maxOf(total, remaining), details, onlyOnce = !loud),
                )
            }
        } catch (_: RuntimeException) {
            // No permission or no notification service.
        }
    }

    /** The notes of these mails go; the summary goes with the last two. */
    fun cancel(mailIds: Collection<Long>) {
        if (mailIds.isEmpty()) return
        try {
            val manager = manager
            val gone = mailIds.toSet()
            val before = manager.activeNotifications.filter { it.tag?.startsWith(NOTE) == true }
            val removed = before.filter { it.tag!!.removePrefix(NOTE).toLongOrNull() in gone }
            removed.forEach { manager.cancel(it.tag, NOTE_ID) }
            val accounts = removed.mapNotNull { it.notification.extras.getString(ACCOUNT) }.toSet()
            for (account in accounts) {
                val left = before.count { it.isNoteOf(account) } - removed.count { it.isNoteOf(account) }
                val summary = manager.activeNotifications.firstOrNull { it.tag == summaryTag(account) } ?: continue
                if (left < 2) {
                    manager.cancel(summaryTag(account), SUMMARY_ID)
                } else {
                    val extras = summary.notification.extras
                    val count = maxOf(left, extras.getInt(COUNT, left) - removed.count { it.isNoteOf(account) })
                    manager.notify(
                        summaryTag(account), SUMMARY_ID,
                        summary(
                            account, extras.getString(TITLE).orEmpty(), summary.notification.color, count,
                            settings.lockScreenDetails, onlyOnce = true,
                        ),
                    )
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    /** Ids of the notes that are on screen now, by account. */
    fun shown(): Map<String, Set<Long>> =
        try {
            manager.activeNotifications.filter { it.tag?.startsWith(NOTE) == true }
                .groupBy({ it.notification.extras.getString(ACCOUNT).orEmpty() }, { it.tag!!.removePrefix(NOTE).toLong() })
                .mapValues { it.value.toSet() }
        } catch (_: RuntimeException) {
            emptyMap()
        }

    /** Whether the user switched the channel of the account off in Android. */
    fun channelBlocked(accountId: String): Boolean =
        manager.getNotificationChannel(channel(accountId))?.importance == NotificationManager.IMPORTANCE_NONE

    /** Notes and summary of an account whose notifications were switched off. */
    fun cancelAccount(accountId: String) {
        try {
            val manager = manager
            manager.activeNotifications.filter { it.isNoteOf(accountId) || it.tag == summaryTag(accountId) }
                .forEach { manager.cancel(it.tag, it.id) }
        } catch (_: RuntimeException) {
        }
    }

    /** Notes, summary and channel of an account that is gone. */
    fun forget(accountId: String) {
        try {
            cancelAccount(accountId)
            manager.deleteNotificationChannel(channel(accountId))
        } catch (_: RuntimeException) {
        }
    }

    private fun android.service.notification.StatusBarNotification.isNoteOf(accountId: String) =
        tag?.startsWith(NOTE) == true && notification.extras.getString(ACCOUNT) == accountId

    private fun note(
        accountId: String,
        color: Int,
        note: NewMailNote,
        details: Boolean,
        onlyOnce: Boolean,
        alone: Boolean = false,
    ): Notification {
        val title = note.fromName.ifBlank { note.fromAddress }
        val subject = note.subject.ifBlank { context.getString(R.string.mail_no_subject) }
        val public = Notification.Builder(context, channel(accountId))
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setContentTitle(context.getString(R.string.mail_new_public))
            .build()
        return Notification.Builder(context, channel(accountId))
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setColor(color)
            .setContentTitle(title)
            .setContentText(subject)
            .setStyle(Notification.BigTextStyle().bigText(listOf(subject, note.preview).filter { it.isNotBlank() }.joinToString("\n")))
            .setWhen(note.receivedAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(openMailIntent(context, note.id))
            .addAction(action(R.string.mail_action_read, MailNotificationReceiver.READ, note.id))
            .apply { if (note.canArchive) addAction(action(R.string.mail_action_archive, MailNotificationReceiver.ARCHIVE, note.id)) }
            .addAction(action(R.string.mail_action_delete, MailNotificationReceiver.DELETE, note.id))
            .setGroup(group(accountId))
            // A lone note has no summary that could alert for it.
            .setGroupAlertBehavior(if (alone) Notification.GROUP_ALERT_ALL else Notification.GROUP_ALERT_SUMMARY)
            .setOnlyAlertOnce(onlyOnce)
            .setCategory(Notification.CATEGORY_EMAIL)
            .setVisibility(if (details) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
            .apply { if (!details) setPublicVersion(public) }
            .addExtras(Bundle().apply { putString(ACCOUNT, accountId) })
            .build()
    }

    private fun summary(
        accountId: String,
        accountTitle: String,
        color: Int,
        count: Int,
        details: Boolean,
        onlyOnce: Boolean,
    ): Notification {
        val text = context.resources.getQuantityString(R.plurals.mail_new_count, count, count)
        val public = Notification.Builder(context, channel(accountId))
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setContentTitle(text)
            .build()
        return Notification.Builder(context, channel(accountId))
            .setSmallIcon(R.drawable.ic_notify_mail)
            .setColor(color)
            .setContentTitle(text)
            .setContentText(accountTitle)
            .setGroup(group(accountId))
            .setGroupSummary(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setOnlyAlertOnce(onlyOnce)
            .setAutoCancel(true)
            .setContentIntent(openInboxIntent(context, accountId))
            .setCategory(Notification.CATEGORY_EMAIL)
            .setVisibility(if (details) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
            .apply { if (!details) setPublicVersion(public) }
            .addExtras(Bundle().apply { putString(ACCOUNT, accountId); putInt(COUNT, count); putString(TITLE, accountTitle) })
            .build()
    }

    private fun action(label: Int, name: String, mailId: Long): Notification.Action =
        Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_notify_mail),
            context.getString(label),
            MailNotificationReceiver.pending(context, name, mailId),
        ).build()

    /**
     * Makes the notes on screen follow the setting for the lock screen at once: the visibility and the public
     * version change, nothing else (no new sound).
     */
    fun refreshLockScreen() {
        try {
            val details = settings.lockScreenDetails
            for (active in manager.activeNotifications) {
                val tag = active.tag ?: continue
                val account = active.notification.extras.getString(ACCOUNT) ?: continue
                val summary = tag == summaryTag(account)
                if (!summary && !tag.startsWith(NOTE)) continue
                val count = active.notification.extras.getInt(COUNT, 0)
                val public = Notification.Builder(context, channel(account))
                    .setSmallIcon(R.drawable.ic_notify_mail)
                    .setContentTitle(
                        if (summary) context.resources.getQuantityString(R.plurals.mail_new_count, count, count)
                        else context.getString(R.string.mail_new_public),
                    )
                    .build()
                val rebuilt = Notification.Builder.recoverBuilder(context, active.notification)
                    .setOnlyAlertOnce(true)
                    .setVisibility(if (details) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
                    .setPublicVersion(if (details) null else public)
                    .build()
                manager.notify(tag, active.id, rebuilt)
            }
        } catch (_: RuntimeException) {
        }
    }

    private fun channel(accountId: String) = "mail:$accountId"
    private fun group(accountId: String) = "mails:$accountId"
    private fun summaryTag(accountId: String) = "mails:$accountId"

    private companion object {
        const val GROUP = "mail"
        const val NOTE = "mail:"
        const val NOTE_ID = 10
        const val SUMMARY_ID = 11
        const val MAX_NOTES = 10
        const val ACCOUNT = "prudii.account"
        const val COUNT = "prudii.count"
        const val TITLE = "prudii.title"
    }
}
