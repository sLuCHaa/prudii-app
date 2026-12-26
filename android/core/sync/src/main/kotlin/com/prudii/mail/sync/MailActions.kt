package com.prudii.mail.sync

import androidx.room.withTransaction
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity

sealed interface QueueResult {
    /**
     * [targets]: the kinds of folders the mails go to. Mails that need nothing have no action.
     * [accounts]: the accounts the queued actions belong to.
     */
    data class Queued(val opIds: List<Long>, val targets: Set<FolderRole> = emptySet(), val accounts: Set<String> = emptySet()) : QueueResult
    data class NoFolder(val role: FolderRole) : QueueResult

    /** A move goes to a folder of another account than one of the mails; nothing is queued. */
    data object OtherAccount : QueueResult
}

/** Of the actions to undo: [back] were taken back, [open] were sent, but still wait or have failed. The rest is done. */
data class Undone(val back: Int, val open: Int)

/**
 * What the user does with mails. Nothing here touches the server or the mail rows: an action is queued, the queries
 * cover the stored state with it, and [PendingOpRunner] sends it. Moves and deletes wait [UNDO_MILLIS] first.
 */
class MailActions(
    private val db: AppDatabase,
    private val clock: () -> Long,
    private val send: (accountId: String, delayMillis: Long) -> Unit,
) {
    suspend fun markRead(mailIds: Set<Long>, read: Boolean): QueueResult = flag(mailIds, OpType.READ, read)

    suspend fun star(mailIds: Set<Long>, starred: Boolean): QueueResult = flag(mailIds, OpType.STAR, starred)

    suspend fun archive(mailIds: Set<Long>): QueueResult = move(mailIds, FolderRole.ARCHIVE)

    suspend fun trash(mailIds: Set<Long>): QueueResult = move(mailIds, FolderRole.TRASH)

    /** Only within one account. */
    suspend fun moveTo(mailIds: Set<Long>, folderId: Long): QueueResult {
        val queued = mutableListOf<Long>()
        val accounts = linkedSetOf<String>()
        var role: FolderRole? = null
        val result = db.withTransaction {
            val target = db.folderDao().folder(folderId) ?: return@withTransaction QueueResult.NoFolder(FolderRole.CUSTOM)
            val mails = mails(mailIds)
            if (mails.any { it.accountId != target.accountId }) return@withTransaction QueueResult.OtherAccount
            for (mail in mails) {
                if (mail.folderId == target.id) continue
                queued += queue(mail, OpType.MOVE, null, target.id, clock() + UNDO_MILLIS)
                accounts += mail.accountId
                role = target.role
            }
            null
        }
        if (result != null) return result
        accounts.forEach { send(it, UNDO_MILLIS) }
        return QueueResult.Queued(queued, setOfNotNull(role), accounts)
    }

    /** Only for mails in the trash, after the user has confirmed. */
    suspend fun deleteForever(mailIds: Set<Long>): QueueResult {
        val queued = mutableListOf<Long>()
        val accounts = linkedSetOf<String>()
        db.withTransaction {
            val trash = db.folderDao()
            for (mail in mails(mailIds)) {
                if (trash.folder(mail.folderId)?.role != FolderRole.TRASH) continue
                queued += queue(mail, OpType.DELETE, null, null, clock() + UNDO_MILLIS)
                accounts += mail.accountId
            }
        }
        accounts.forEach { send(it, UNDO_MILLIS) }
        return QueueResult.Queued(queued, accounts = accounts)
    }

    /**
     * Empties the trash folders [folderIds], after the user has confirmed. Anything that is not a trash folder is skipped,
     * so no other folder can be emptied by mistake. A server account gets one action per folder, which deletes everything
     * in it on the server, the mails the device never loaded too; a POP3 account has its mails on the device only, so each
     * of them is deleted like in [deleteForever]. There is no time to take it back: the question came first.
     */
    suspend fun emptyTrash(folderIds: Set<Long>): QueueResult {
        val queued = mutableListOf<Long>()
        val accounts = linkedSetOf<String>()
        db.withTransaction {
            val kinds = db.accountDao().accounts().associate { it.id to it.kind }
            for (folderId in folderIds) {
                val folder = db.folderDao().folder(folderId) ?: continue
                if (folder.role != FolderRole.TRASH) continue
                if (kinds[folder.accountId] == AccountKind.POP3) {
                    for (mail in mails(db.mailDao().idsInFolder(folder.id).toSet())) {
                        queued += queue(mail, OpType.DELETE, null, null, clock() + UNDO_MILLIS)
                        accounts += mail.accountId
                    }
                } else {
                    // The mail id of this action is the negative folder id: one action per folder, and no mail has such an id.
                    queued += queueFor(folder.accountId, -folder.id, OpType.EMPTY_TRASH, null, folder.id, clock())
                    accounts += folder.accountId
                }
            }
        }
        accounts.forEach { send(it, 0) }
        return QueueResult.Queued(queued, setOf(FolderRole.TRASH), accounts)
    }

    /** An action that was sent once stays, even if it waits again or has failed: the server may have done it. */
    suspend fun undo(opIds: List<Long>): Undone = db.withTransaction {
        val back = opIds.count { db.pendingOpDao().deleteUnsent(it) > 0 }
        Undone(back, opIds.count { db.pendingOpDao().byId(it) != null })
    }

    /** A failed action tries again from the start. */
    suspend fun retry(opId: Long) {
        val op = db.withTransaction {
            val op = db.pendingOpDao().byId(opId) ?: return@withTransaction null
            db.pendingOpDao().reset(opId)
            op
        } ?: return
        send(op.accountId, 0)
    }

    /** Only the action goes; the mail row stays as the server last showed it. */
    suspend fun discard(opId: Long) {
        db.pendingOpDao().delete(opId)
    }

    /** In parts: SQLite takes a limited number of values in one query. */
    private suspend fun mails(ids: Set<Long>): List<MailEntity> = ids.chunked(900).flatMap { db.mailDao().byIds(it) }

    private suspend fun flag(mailIds: Set<Long>, type: OpType, value: Boolean): QueueResult {
        val queued = mutableListOf<Long>()
        val accounts = linkedSetOf<String>()
        db.withTransaction {
            for (mail in mails(mailIds)) {
                queued += queue(mail, type, value, null, clock())
                accounts += mail.accountId
            }
        }
        accounts.forEach { send(it, 0) }
        return QueueResult.Queued(queued, accounts = accounts)
    }

    private suspend fun move(mailIds: Set<Long>, role: FolderRole): QueueResult {
        val queued = mutableListOf<Long>()
        val accounts = linkedSetOf<String>()
        val roles = mutableSetOf<FolderRole>()
        val missing = db.withTransaction {
            val mails = mails(mailIds)
            val kinds = db.accountDao().accounts().associate { it.id to it.kind }
            val targets = HashMap<String, FolderEntity?>()
            for (accountId in mails.map { it.accountId }.distinct()) {
                val folders = db.folderDao().folders(accountId)
                // Gmail has no archive folder: "All Mail" is where an archived mail lives.
                val folder = folders.firstOrNull { it.role == role }
                    ?: if (role == FolderRole.ARCHIVE && kinds[accountId] == AccountKind.GMAIL) folders.firstOrNull { it.role == FolderRole.ALL } else null
                targets[accountId] = folder
            }
            // One account without the folder: nothing is queued at all.
            if (targets.values.any { it == null }) return@withTransaction true
            for (mail in mails) {
                val target = targets.getValue(mail.accountId)!!
                if (mail.folderId == target.id) continue
                queued += queue(mail, OpType.MOVE, null, target.id, clock() + UNDO_MILLIS)
                accounts += mail.accountId
                roles += target.role
            }
            false
        }
        if (missing) return QueueResult.NoFolder(role)
        accounts.forEach { send(it, UNDO_MILLIS) }
        return QueueResult.Queued(queued, roles, accounts)
    }

    /** One action per mail and type: a new tap replaces the value and raises the revision. */
    private suspend fun queue(mail: MailEntity, type: OpType, value: Boolean?, target: Long?, notBefore: Long): Long =
        queueFor(mail.accountId, mail.id, type, value, target, notBefore)

    private suspend fun queueFor(accountId: String, mailId: Long, type: OpType, value: Boolean?, target: Long?, notBefore: Long): Long {
        val dao = db.pendingOpDao()
        val existing = dao.byMailAndType(mailId, type)
        if (existing == null) {
            return dao.insert(
                PendingOpEntity(
                    accountId = accountId, mailId = mailId, type = type, value = value, targetFolderId = target, revision = 1,
                    started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = notBefore, createdAt = clock(),
                ),
            )
        }
        dao.update(
            existing.copy(
                value = value, targetFolderId = target, revision = existing.revision + 1, attempts = 0, state = OpState.WAITING,
                reason = null, notBefore = notBefore,
            ),
        )
        return existing.id
    }
}
