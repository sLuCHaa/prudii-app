package com.prudii.mail.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.OutboxCleanupEntity
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val MAX_CHECKS = 3
const val MAX_WAIT_MILLIS = 60 * 60 * 1000L
/** The first look comes this long after the doubt arose (the first of the runner's CHECK_STEPS). */
private const val FIRST_CHECK_MILLIS = 10_000L
private const val ASK_AFTER_MILLIS = 15 * 60 * 1000L
private const val STRAY_MAIL_AGE_MILLIS = 3600_000L

sealed interface QueueMail {
    data class Queued(val id: Long) : QueueMail
    data object AlreadyQueued : QueueMail
    data object NoSpace : QueueMail
    data object DraftGone : QueueMail
}

data class OutboxItem(val mail: OutboxEntity, val recipients: List<Recipient>, val subject: String, val bytes: Long) {
    override fun toString() = "OutboxItem(redacted)"
}

/** UNCERTAIN, and checks == MAX_CHECKS or unclear for 15 minutes. */
fun OutboxItem.asks(now: Long): Boolean =
    mail.state == OutboxState.UNCERTAIN && (mail.checks >= MAX_CHECKS || now - mail.changedAt >= ASK_AFTER_MILLIS)

/**
 * The outbox. Every change names the state it expects in its WHERE (and the owner for SENDING), so two runs, two processes or
 * the user can never both win. A row with handedOver = true goes back to QUEUED only by [resend] (the user) or [later] (the
 * server refused it). Nothing here logs or throws with names, addresses or texts.
 */
class OutboxStore(
    private val db: AppDatabase,
    private val root: File,
    private val drafts: File,
    private val clock: () -> Long,
    val owner: String,
) {
    private val dao get() = db.outboxDao()
    private val queueLock = Mutex()

    /** [write] fills the mail file. The row exists only after the file is complete. */
    suspend fun queue(draftId: Long, messageId: String, delayMillis: Long, write: suspend (File) -> Unit): QueueMail = queueLock.withLock {
        val first = verdict(draftId)
        if (first != null) return first
        root.mkdirs()
        val name = "${UUID.randomUUID()}.eml"
        val part = File(root, "$name.part")
        val target = File(root, name)
        try {
            write(part)
            if (!part.renameTo(target)) throw IOException()
        } catch (e: CancellationException) {
            part.delete(); throw e
        } catch (e: IOException) {
            part.delete(); target.delete(); return QueueMail.NoSpace
        } catch (e: Throwable) {
            part.delete(); target.delete(); throw e
        }
        val now = clock()
        // From the insert on, the row and its file belong together: a cancel must not split them.
        return withContext(NonCancellable) {
            try {
                val result = db.withTransaction {
                    val gone = verdict(draftId)
                    if (gone != null) return@withTransaction gone
                    val draft = db.draftDao().byId(draftId) ?: return@withTransaction QueueMail.DraftGone
                    val id = dao.insert(
                        OutboxEntity(
                            accountId = draft.accountId, draftId = draftId, messageId = messageId, source = name, state = OutboxState.QUEUED, owner = null,
                            handedOver = false, attempts = 0, checks = 0, notBefore = now + delayMillis, reason = null, remoteId = null, remoteReady = false,
                            filed = false, queuedAt = now, changedAt = now,
                        ),
                    )
                    QueueMail.Queued(id)
                }
                if (result !is QueueMail.Queued) target.delete()
                result
            } catch (e: SQLiteConstraintException) {
                target.delete()
                QueueMail.AlreadyQueued
            } catch (e: Throwable) {
                // Delete the file only if no row points to it.
                if (runCatching { dao.sources() }.getOrNull()?.contains(name) == false) target.delete()
                throw e
            }
        }
    }

    private suspend fun verdict(draftId: Long): QueueMail? = when {
        db.draftDao().byId(draftId) == null -> QueueMail.DraftGone
        dao.byDraft(draftId) != null -> QueueMail.AlreadyQueued
        else -> null
    }

    /** Undo and edit. Only QUEUED with handedOver = false, or FAILED. True: it is a draft again. */
    suspend fun backToDraft(id: Long): Boolean {
        val row = db.withTransaction {
            val row = dao.byId(id) ?: return@withTransaction null
            if (dao.deleteForUndo(id) == 0) return@withTransaction null
            row.remoteId?.let { dao.insertCleanupOnce(OutboxCleanupEntity(row.accountId, it)) }
            row
        } ?: return false
        File(root, row.source).delete()
        return true
    }

    /** QUEUED, FAILED or UNCERTAIN, never while SENDING. Deletes mail, draft and files. */
    suspend fun discard(id: Long): Boolean {
        val row = db.withTransaction {
            val row = dao.byId(id) ?: return@withTransaction null
            if (dao.deleteForDiscard(id) == 0) return@withTransaction null
            row.remoteId?.let { dao.insertCleanupOnce(OutboxCleanupEntity(row.accountId, it)) }
            db.draftDao().delete(row.draftId)
            row
        } ?: return false
        removeFiles(row)
        return true
    }

    suspend fun claimNext(accountId: String): OutboxEntity? {
        // Claim and read are one step: a cancel in between must not leave a SENDING row nobody holds.
        val row = withContext(NonCancellable) {
            while (true) {
                val now = clock()
                val id = dao.nextDue(accountId, now, MAX_WAIT_MILLIS) ?: return@withContext null
                if (dao.claim(id, owner, now, MAX_WAIT_MILLIS) == 1) {
                    return@withContext dao.byId(id)?.takeIf { it.state == OutboxState.SENDING && it.owner == owner }
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            // Cancelled while claiming: the caller never gets the row, so it goes back as it was.
            if (row != null) withContext(NonCancellable) { dao.release(row.id, owner, clock()) }
            throw e
        }
        return row
    }

    suspend fun setRemote(id: Long, remoteId: String?, ready: Boolean) {
        dao.setRemote(id, owner, remoteId, ready && remoteId != null, clock())
    }

    /** Throws if the row is not ours any more. */
    suspend fun handOver(id: Long) {
        if (dao.handOver(id, owner, clock()) == 0) throw IllegalStateException("outbox row is not ours")
    }

    suspend fun sent(id: Long, filed: Boolean) {
        dao.sent(id, owner, filed, clock())
    }

    /** [canLook] false: checks = MAX_CHECKS, the user is asked at once; also for a row that is UNCERTAIN already. */
    suspend fun unclear(id: Long, canLook: Boolean) {
        if (dao.unclear(id, owner, if (canLook) 0 else MAX_CHECKS, clock()) == 0 && !canLook) dao.unclearAgain(id, MAX_CHECKS)
    }

    /** SENDING -> QUEUED, handedOver = false: the server certainly did not take it. */
    suspend fun later(id: Long, notBefore: Long, reason: OutboxReason?, countAttempt: Boolean) {
        dao.later(id, owner, notBefore, reason, if (countAttempt) 1 else 0, clock())
    }

    /** Task 8: the user-visible UNCERTAIN row turned out to be in Sent. handedOver stays. */
    suspend fun sentFromUncertain(id: Long, filed: Boolean) {
        dao.sentFromUncertain(id, filed, clock())
    }

    suspend fun failed(id: Long, reason: OutboxReason) {
        dao.failed(id, owner, reason, clock())
    }

    /** All waiting mails of the account and the one we hold: FAILED with LOGIN. QUEUED with handedOver: UNCERTAIN. */
    suspend fun loginRefused(accountId: String) {
        val now = clock()
        db.withTransaction {
            // Mails the server may already have: no new login can show that, so the user is asked at once.
            dao.refuseHandedOver(accountId, owner, MAX_CHECKS, now)
            dao.refuseQueued(accountId, now)
            dao.refuseOwn(accountId, owner, now)
        }
    }

    /** Signed in again: FAILED with LOGIN goes back to QUEUED. */
    suspend fun loginBack(accountId: String) {
        dao.loginBack(accountId, clock())
    }

    /** The user wants it sent again: QUEUED; after UNCERTAIN handedOver stays true, so the run looks first. */
    suspend fun resend(id: Long): Boolean = dao.resend(id, clock()) == 1

    /** After resend: looked again, it is not in Sent. Only while SENDING and ours. */
    suspend fun clearHandOver(id: Long) {
        dao.clearHandOver(id, owner, clock())
    }

    /** The user says it has arrived: SENT, the copy is still to be filed. */
    suspend fun arrived(id: Long): Boolean = dao.arrived(id, clock()) == 1

    /** Looked for it. [count] false: could not look. */
    suspend fun checked(id: Long, notBefore: Long, count: Boolean) {
        dao.checked(id, notBefore, if (count) 1 else 0, MAX_CHECKS)
    }

    suspend fun copyLater(id: Long, notBefore: Long) {
        dao.copyLater(id, notBefore)
    }

    /** Stays SENT, reason COPY. */
    suspend fun copyFailed(id: Long) {
        dao.copyFailed(id, clock())
    }

    suspend fun retryCopy(id: Long) {
        dao.retryCopy(id, clock())
    }

    /** Removes row, mail file, draft and its files. */
    suspend fun filed(id: Long) {
        val row = db.withTransaction {
            val row = dao.byId(id) ?: return@withTransaction null
            if (dao.deleteSent(id) == 0) return@withTransaction null
            db.draftDao().delete(row.draftId)
            row
        } ?: return
        removeFiles(row)
    }

    /** SENDING of another owner: handedOver ? UNCERTAIN : QUEUED. */
    suspend fun recover() {
        val now = clock()
        db.withTransaction {
            dao.recoverHandedOver(owner, now)
            dao.recoverNotHandedOver(owner, now)
        }
    }

    fun all(): Flow<List<OutboxItem>> = combine(dao.watchAll(), dao.watchQueuedDrafts()) { rows, drafts ->
        val byId = drafts.associateBy { it.id }
        rows.mapNotNull { row ->
            val draft = byId[row.draftId] ?: return@mapNotNull null
            OutboxItem(row, draft.to + draft.cc + draft.bcc, draft.subject, File(root, row.source).length())
        }
    }.flowOn(Dispatchers.IO)

    /** Everything the runner has to do next, and when. Null: nothing. Accounts in [skip] have no work for the runner. */
    suspend fun nextWork(skip: Set<String> = emptySet()): Long? {
        val now = clock()
        return dao.all().filter { it.accountId !in skip }.mapNotNull { row ->
            val at = if (row.notBefore > now + MAX_WAIT_MILLIS) now else row.notBefore
            when (row.state) {
                OutboxState.QUEUED -> at
                OutboxState.UNCERTAIN -> if (row.checks >= MAX_CHECKS || now - row.changedAt >= ASK_AFTER_MILLIS) null
                else if (row.checks == 0) maxOf(at, row.changedAt + FIRST_CHECK_MILLIS) else at
                OutboxState.SENT -> if (row.reason == OutboxReason.COPY) null else at
                OutboxState.SENDING, OutboxState.FAILED -> null
            }
        }.minOrNull()
    }

    suspend fun isSending(): Boolean = dao.sendingCount() > 0

    /** UNCERTAIN rows of the account the runner still looks for. */
    suspend fun dueChecks(accountId: String): List<OutboxEntity> {
        val now = clock()
        return dao.dueChecks(accountId, now, MAX_WAIT_MILLIS, MAX_CHECKS, now - ASK_AFTER_MILLIS, FIRST_CHECK_MILLIS)
    }

    /** SENT rows of the account whose copy is not filed yet and not given up. */
    suspend fun dueCopies(accountId: String): List<OutboxEntity> = dao.dueCopies(accountId, clock(), MAX_WAIT_MILLIS)

    /** Accounts with something for the runner to do. */
    suspend fun accountsWithWork(): List<String> = dao.accountsWithWork()

    /** Outlook drafts to delete at the server; [cleanupDone] when gone (404 counts). */
    suspend fun cleanups(): List<OutboxCleanupEntity> = dao.allCleanups()

    suspend fun cleanupDone(accountId: String, remoteId: String) {
        dao.deleteCleanup(accountId, remoteId)
    }

    /** Files without a row, older than one hour. */
    suspend fun sweep() {
        val limit = clock() - STRAY_MAIL_AGE_MILLIS
        val known = dao.sources().toSet()
        for (f in root.listFiles { file -> file.isFile }.orEmpty()) {
            if (f.name !in known && f.lastModified() < limit) f.delete()
        }
    }

    private fun removeFiles(row: OutboxEntity) {
        File(root, row.source).delete()
        File(drafts, row.draftId.toString()).deleteRecursively()
    }
}
