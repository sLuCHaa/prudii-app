package com.prudii.mail

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.prudii.mail.sync.MailActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The buttons of a mail notification: "Read", "Archive", "Delete". The id of the mail is in the data. */
class MailNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.action ?: return
        val mailId = intent.data?.lastPathSegment?.toLongOrNull() ?: return
        val app = context.applicationContext as? PrudiiApp ?: return
        // The process may have been started only for this: the work goes on after onReceive returns.
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                handle(app.sync.mail.actions, app.sync.notifier, name, mailId)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        const val READ = "com.prudii.mail.action.READ"
        const val ARCHIVE = "com.prudii.mail.action.ARCHIVE"
        const val DELETE = "com.prudii.mail.action.DELETE"

        /** Different mails get different `data`, so their buttons never share a PendingIntent. */
        fun pending(context: Context, action: String, mailId: Long): PendingIntent {
            val intent = Intent(context, MailNotificationReceiver::class.java)
                .setAction(action)
                .setData(Uri.parse("prudii://mail/$mailId"))
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** The note goes first, at once; then the action is queued (it is sent at the next fetch, offline too). */
        internal suspend fun handle(actions: MailActions, notifier: MailNotifier, action: String, mailId: Long) {
            notifier.cancel(listOf(mailId))
            withContext(NonCancellable) {
                // A locked database or a deleted account must not end the process; the mail stays as it was.
                try {
                    when (action) {
                        READ -> actions.markRead(setOf(mailId), true)
                        ARCHIVE -> actions.archive(setOf(mailId))
                        DELETE -> actions.trash(setOf(mailId))
                    }
                } catch (_: RuntimeException) {
                }
            }
        }
    }
}
