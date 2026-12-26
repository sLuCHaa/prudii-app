package com.prudii.mail.mail.pop3

import androidx.room.withTransaction
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Local only, never opens a connection: a POP3 account has four folders on the device and no server copy to change.
 * Read, star and move are done once the queue has the answer; the queue itself sets the flags and the folder.
 */
class Pop3Actions(private val db: AppDatabase, private val files: Pop3Files) : RemoteActions {
    override suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean): ActionResult = ActionResult.Done

    override suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean): ActionResult = ActionResult.Done

    /** The mail keeps its id: the queue moves the row. */
    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String): ActionResult {
        val known = db.folderDao().folders(accountId).any { it.path == targetPath }
        return if (known) ActionResult.Moved(mail.remoteId) else ActionResult.Refused
    }

    /** The mails of a POP3 trash go one by one through [delete]; there is nothing on a server to empty in one go. */
    override suspend fun emptyTrash(accountId: String, folderPath: String): ActionResult = ActionResult.Refused

    /**
     * The row of the mail becomes the marker DELETED (Message-ID, date, sha256 stay), the source file goes. The marker
     * is written first: a crash in between leaves a file that no row refers to, never a mail that can come back. The
     * mail row itself is removed by the queue after [ActionResult.Done]. A mail that was never fetched whole (over the
     * size limit) leaves a marker without sha256: it is never deleted on the server.
     */
    override suspend fun delete(accountId: String, mail: RemoteMailRef): ActionResult {
        val id = mail.remoteId
        if (id.isEmpty() || '/' in id || '\\' in id || id == "." || id == "..") return ActionResult.Gone
        val source = "$id.eml"
        val found = db.withTransaction {
            val dao = db.pop3MailDao()
            val row = dao.bySource(accountId, source) ?: return@withTransaction false
            // A copy of a sent mail was never on the server: no marker is needed, and one without UIDL would look like a reset.
            if (row.isSentCopy()) {
                dao.delete(row.id)
                return@withTransaction true
            }
            val sha = if (row.state == Pop3State.STORED) row.sha256 else null
            dao.update(row.copy(state = Pop3State.DELETED, source = null, mailId = null, sha256 = sha))
            true
        }
        if (!found) return ActionResult.Gone
        // The marker is written: cancelling now must not leave the source file behind.
        withContext(NonCancellable + files.io) { files.delete(accountId, source) }
        return ActionResult.Done
    }
}
