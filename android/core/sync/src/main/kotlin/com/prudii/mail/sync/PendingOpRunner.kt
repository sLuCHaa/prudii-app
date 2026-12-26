package com.prudii.mail.sync

import android.util.Log
import androidx.room.withTransaction
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef
import kotlinx.coroutines.CancellationException

const val MAX_ATTEMPTS = 10
const val UNDO_MILLIS = 5_000L

/** [done] and [failed] count this run; [waiting] is what still waits for the account. */
data class PendingResult(val done: Int, val waiting: Int, val failed: Int, val needsLogin: Boolean, val notBefore: Long? = null)

/**
 * Sends the waiting actions of an account. The stored mail rows keep the server state; an action covers it in the
 * queries until the server has accepted it, so a sync can never turn an action back.
 */
class PendingOpRunner(
    private val db: AppDatabase,
    private val actions: (AccountKind) -> RemoteActions?,
    private val events: SyncEvents,
    private val clock: () -> Long,
) {
    /** The caller holds the account lock. No connection if nothing is due. */
    suspend fun run(accountId: String): PendingResult {
        val dao = db.pendingOpDao()
        val due = dao.due(accountId, clock()).sortedWith(compareBy({ it.type.ordinal }, { it.createdAt }, { it.id }))
        if (due.isEmpty()) return PendingResult(0, dao.waitingCount(accountId), 0, false)
        val kind = db.accountDao().accounts().firstOrNull { it.id == accountId }?.kind
            ?: return PendingResult(0, dao.waitingCount(accountId), 0, false)
        val remote = actions(kind) ?: return PendingResult(0, dao.waitingCount(accountId), 0, false)

        var done = 0
        var failed = 0
        var needsLogin = false
        var notBefore: Long? = null
        // Mails with an action on hold: their later actions wait too, so that READ still goes before MOVE.
        val onHold = HashSet<Long>()
        for (planned in due) {
            if (planned.mailId in onHold) continue
            // It may have been taken back or tapped again since the list was read.
            val op = dao.byId(planned.id)?.takeIf { it.state == com.prudii.mail.data.db.OpState.WAITING } ?: continue
            if (op.type == OpType.EMPTY_TRASH) {
                val folder = op.targetFolderId?.let { db.folderDao().folder(it) }?.takeIf { it.role == FolderRole.TRASH }
                if (folder == null) {
                    if (failOp(kind, op)) failed++
                    continue
                }
                // A mail the user has just taken out of the trash must not go with the rest: moves are sent first.
                if (dao.waitingMovesFrom(folder.id) > 0) continue
                if (dao.markStarted(op.id, op.revision) == 0) continue
                val answer = try {
                    sendEmpty(remote, accountId, folder.path)
                } catch (e: java.io.IOException) {
                    Log.w(TAG, "Network lost: ${e.javaClass.simpleName}")
                    break
                }
                when (answer) {
                    ActionResult.NeedsLogin -> { needsLogin = true; break }
                    ActionResult.Refused -> if (refuse(kind, op)) failed++
                    ActionResult.Done, ActionResult.Gone -> { settleEmpty(op, folder.id); done++ }
                    is ActionResult.Pause -> { notBefore = answer.notBeforeMillis; break }
                    ActionResult.RetryLater, is ActionResult.Moved -> Unit
                }
                continue
            }
            val mail = db.mailDao().byId(op.mailId)
            if (mail == null) {
                // A move must stay visible; the others have nothing left to do.
                if (op.type == OpType.MOVE) {
                    if (failOp(kind, op)) failed++
                    continue
                }
                dao.delete(op.id)
                events.record(kind, SyncWord.OP_MOOT)
                done++
                continue
            }
            val folder = db.folderDao().folder(mail.folderId) ?: continue
            // No number: the folder is still to be matched again, or a fetch did not find the mail there any more. In the
            // second case a move goes on without a number: the mail may be in its target already.
            val lost = op.type == OpType.MOVE && folder.backfillTo == 0L && (kind == AccountKind.IMAP || kind == AccountKind.GMAIL)
            val remoteId = mail.remoteId ?: if (lost) "" else continue
            val targetPath = if (op.type == OpType.MOVE) op.targetFolderId?.let { db.folderDao().folder(it)?.path } else null
            if (op.type == OpType.MOVE && targetPath == null) {
                if (failOp(kind, op)) failed++
                continue
            }
            val ref = RemoteMailRef(folder.path, remoteId, mail.messageId, op.attempts + if (op.started) 1 else 0, mail.gmailId, folder.uidValidity)
            // Taken back or tapped again since it was read: do not send what the user no longer wants.
            if (dao.markStarted(op.id, op.revision) == 0) continue
            val result = try {
                send(remote, accountId, op, ref, targetPath)
            } catch (e: java.io.IOException) {
                // The network is down: every further action would wait for its time limit as well.
                Log.w(TAG, "Network lost: ${e.javaClass.simpleName}")
                break
            }
            when (result) {
                ActionResult.RetryLater -> onHold += op.mailId
                ActionResult.NeedsLogin -> { needsLogin = true; break }
                ActionResult.Refused -> if (refuse(kind, op)) failed++
                ActionResult.Done -> when (settle(kind, op, gone = false)) { Outcome.DONE -> done++; Outcome.FAILED -> failed++ }
                ActionResult.Gone -> when (settle(kind, op, gone = true)) { Outcome.DONE -> done++; Outcome.FAILED -> failed++ }
                is ActionResult.Moved -> when (settle(kind, op, gone = false, movedTo = result.remoteId)) {
                    Outcome.DONE -> done++
                    Outcome.FAILED -> failed++
                }
                is ActionResult.Pause -> { notBefore = result.notBeforeMillis; break }
            }
        }
        return PendingResult(done, dao.waitingCount(accountId), failed, needsLogin, notBefore)
    }

    private suspend fun send(remote: RemoteActions, accountId: String, op: PendingOpEntity, ref: RemoteMailRef, targetPath: String?): ActionResult =
        try {
            when (op.type) {
                OpType.READ -> remote.markRead(accountId, ref, op.value == true)
                OpType.STAR -> remote.star(accountId, ref, op.value == true)
                OpType.MOVE -> remote.move(accountId, ref, targetPath!!)
                OpType.DELETE -> remote.delete(accountId, ref)
                // Has its own way through [run]: it has no mail.
                OpType.EMPTY_TRASH -> ActionResult.Refused
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            throw e
        } catch (e: Exception) {
            // Never the message: it may name a folder or an address.
            Log.w(TAG, "Action failed: ${e.javaClass.simpleName}")
            ActionResult.RetryLater
        }

    private suspend fun sendEmpty(remote: RemoteActions, accountId: String, folderPath: String): ActionResult =
        try {
            remote.emptyTrash(accountId, folderPath)
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            throw e
        } catch (e: Exception) {
            // Never the message: it may name a folder or an address.
            Log.w(TAG, "Action failed: ${e.javaClass.simpleName}")
            ActionResult.RetryLater
        }

    /** The server has nothing left in the folder: its rows and their actions are moot. */
    private suspend fun settleEmpty(sent: PendingOpEntity, folderId: Long) {
        db.withTransaction {
            db.pendingOpDao().deleteForFolder(folderId)
            db.mailDao().deleteInFolder(folderId)
            db.pendingOpDao().delete(sent.id)
        }
    }

    private enum class Outcome { DONE, FAILED }

    /**
     * The server accepted the action or has no such mail. All changes land in one transaction. [movedTo]: a move that
     * left the mail in the target folder under this id; the row goes along with its other actions.
     */
    private suspend fun settle(kind: AccountKind, sent: PendingOpEntity, gone: Boolean, movedTo: String? = null): Outcome {
        var outcome = Outcome.DONE
        db.withTransaction {
            val ops = db.pendingOpDao()
            val mails = db.mailDao()
            val current = ops.byId(sent.id)
            // A tap since the request changed the action: the server holds the older value, the new one still waits.
            val unchanged = current == null || current.revision == sent.revision
            when (sent.type) {
                OpType.READ, OpType.STAR -> {
                    if (gone) {
                        // Never dropped silently: the user sees that the server has no such mail any more.
                        if (fail(kind, sent)) outcome = Outcome.FAILED
                    } else {
                        val mail = mails.byId(sent.mailId)
                        if (mail != null) {
                            val read = if (sent.type == OpType.READ) sent.value == true else mail.read
                            val starred = if (sent.type == OpType.STAR) sent.value == true else mail.starred
                            mails.setFlags(mail.id, read, starred)
                            mail.gmailId?.let { mails.setFlagsOfCopies(mail.accountId, it, read, starred) }
                        }
                        if (unchanged) ops.delete(sent.id)
                    }
                }
                OpType.MOVE -> when {
                    gone -> { if (fail(kind, sent)) outcome = Outcome.FAILED }
                    movedTo != null && sent.targetFolderId != null && db.folderDao().folder(sent.targetFolderId!!) != null -> {
                        // The mail is there under a new id. A tap since the request keeps its action, now on the new place.
                        val target = sent.targetFolderId!!
                        // A sync may have stored the mail under its new id already: one row stays, the one with the actions.
                        mails.byRemote(target, movedTo)?.takeIf { it.id != sent.mailId }?.let { twin ->
                            ops.moveOps(twin.id, sent.mailId)
                            ops.failWaitingForMail(twin.id, OpReason.NOT_FOUND)
                            mails.delete(twin.id)
                        }
                        mails.moveTo(sent.mailId, target, movedTo, mails.byId(sent.mailId)?.seenAt)
                        if (unchanged) ops.delete(sent.id)
                    }
                    // Moved, but the target folder is gone: handled like a plain Done below.
                    unchanged -> {
                        ops.delete(sent.id)
                        dropMail(sent.mailId)
                    }
                    else -> {
                        // Tapped again while on its way: the server copy has an unknown number now.
                        mails.detach(sent.mailId)
                        if (fail(kind, sent, OpReason.NOT_FOUND)) outcome = Outcome.FAILED
                    }
                }
                // Settled by [settleEmpty].
                OpType.EMPTY_TRASH -> Unit
                OpType.DELETE -> {
                    ops.delete(sent.id)
                    if (kind == AccountKind.OUTLOOK) {
                        // Nothing matches a detached row again here, so it would stay as a ghost: the mail is gone.
                        ops.failWaitingForMail(sent.mailId, OpReason.NOT_FOUND)
                        mails.delete(sent.mailId)
                    } else {
                        dropMail(sent.mailId)
                    }
                }
            }
        }
        return outcome
    }

    /**
     * The mail left its place on the server; the next sync brings it where it went. Other actions of the mail are never
     * dropped: while one is left, the row stays, detached, and the reload rules settle it.
     */
    private suspend fun dropMail(mailId: Long) {
        if (db.pendingOpDao().countForMail(mailId) == 0) db.mailDao().delete(mailId) else db.mailDao().detach(mailId)
    }

    /** Counts one refusal; true if this was the last one allowed. */
    private suspend fun refuse(kind: AccountKind, op: PendingOpEntity): Boolean = db.withTransaction {
        val ops = db.pendingOpDao()
        if (ops.countRefusal(op.id, op.revision) == 0) return@withTransaction false
        val attempts = ops.byId(op.id)?.attempts ?: 0
        attempts >= MAX_ATTEMPTS && fail(kind, op, OpReason.REFUSED)
    }

    private suspend fun failOp(kind: AccountKind, op: PendingOpEntity): Boolean = db.withTransaction { fail(kind, op, OpReason.NOT_FOUND) }

    private suspend fun fail(kind: AccountKind, op: PendingOpEntity, reason: OpReason = OpReason.NOT_FOUND): Boolean {
        // Nothing changed if the action was no longer waiting.
        if (db.pendingOpDao().fail(op.id, reason) == 0) return false
        // The mail shows the mark the user chose, but the server never got it and will not say anything: compare the folder in full.
        if (op.type == OpType.READ || op.type == OpType.STAR) {
            db.mailDao().byId(op.mailId)?.let { db.folderDao().forgetModSeq(it.folderId) }
        }
        events.record(kind, SyncWord.OP_FAILED)
        return true
    }
}
