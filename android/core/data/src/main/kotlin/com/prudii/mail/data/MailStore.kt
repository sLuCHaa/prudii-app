package com.prudii.mail.data

import androidx.room.withTransaction
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.MailBodyEntity
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.FolderRole

data class MailFlags(val read: Boolean, val starred: Boolean)
data class NewMail(
    val remoteId: String, val messageId: String?, val gmailId: String?, val subject: String, val fromName: String, val fromAddress: String,
    val recipients: String, val receivedAt: Long, val flags: MailFlags, val attachments: List<AttachmentInfo>, val text: String, val html: String?,
    /** A delta item with only the id and what changed: the content fields are empty and must not replace a stored mail. */
    val partial: Boolean = false, val hasRead: Boolean = true, val hasStar: Boolean = true,
    val inReplyTo: String? = null, val references: List<String> = emptyList(),
    val serverThreadId: String? = null, val replyTo: List<String> = emptyList(),
    /** Lower-case names, only those in [MAIL_HEADERS], topmost value. */
    val headers: Map<String, String> = emptyMap(),
    /** Pictures the HTML shows by cid:. Never part of [attachments]. */
    val inlineParts: List<AttachmentInfo> = emptyList(),
    /** The server did not (fully) list the parts: the row stays incomplete and the reader asks again when it is opened. */
    val partsMissing: Boolean = false,
)
data class RemoteFolder(val path: String, val name: String, val role: FolderRole, val selectable: Boolean)

/** Writing side, for the syncers. Every function is one transaction. */
open class MailStore(private val db: AppDatabase) {
    /** Folders missing on the server go, unless an action waits in them. An empty list is no answer: nothing changes. */
    suspend fun putFolders(accountId: String, folders: List<RemoteFolder>): List<FolderEntity> = db.withTransaction {
        val dao = db.folderDao()
        if (dao.accountCount(accountId) == 0 || folders.isEmpty()) return@withTransaction emptyList()
        val known = dao.folders(accountId).associateBy { it.path }
        val wanted = folders.map { it.path }.toSet()
        for (gone in known.values.filter { it.path !in wanted }) {
            if (db.pendingOpDao().countForFolder(gone.id) == 0) dao.delete(gone.id)
        }
        folders.map { remote ->
            val old = known[remote.path]
            if (old == null) {
                val entity = FolderEntity(
                    accountId = accountId, path = remote.path, name = remote.name, role = remote.role, selectable = remote.selectable,
                    uidValidity = null, syncedUpTo = null, backfillTo = null, serverUidNext = null, serverMessages = null,
                    flagsCheckedAt = null, syncedAt = null,
                )
                entity.copy(id = dao.insert(entity))
            } else {
                dao.updateDescription(old.id, remote.name, remote.role, remote.selectable)
                old.copy(name = remote.name, role = remote.role, selectable = remote.selectable)
            }
        }
    }
    /**
     * Returns the ids of rows that did not exist before. Also writes the cursors of [folder]. With [announce], the new
     * unread mails are marked as not yet announced, in the same write that creates them.
     */
    open suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean = false): List<Long> = db.withTransaction {
        val dao = db.mailDao()
        // The folder or its account may be gone by now.
        if (db.folderDao().folder(folder.id) == null) return@withTransaction emptyList()
        val created = ArrayList<Long>()
        mails.forEach { mail ->
            val known = dao.byRemote(folder.id, mail.remoteId)
            // After a reload only a clear match counts: same Message-ID and time, and no second row with both.
            val reloaded = if (known != null) null else mail.messageId?.let { id ->
                dao.reloadCandidates(folder.id, id, mail.receivedAt).singleOrNull()
            }
            if (known != null) {
                if (known.read != mail.flags.read || known.starred != mail.flags.starred) setFlags(known, mail.flags.read, mail.flags.starred)
            } else if (reloaded != null) {
                dao.reattach(reloaded.id, mail.remoteId, mail.flags.read, mail.flags.starred)
            } else {
                val id = dao.insertMail(
                    MailEntity(
                        accountId = folder.accountId, folderId = folder.id, remoteId = mail.remoteId, messageId = mail.messageId, gmailId = mail.gmailId,
                        subject = mail.subject, fromName = mail.fromName, fromAddress = mail.fromAddress, recipients = mail.recipients,
                        receivedAt = mail.receivedAt, preview = preview(mail.text), read = mail.flags.read, starred = mail.flags.starred,
                        attachments = mail.attachments, threadKey = keyOf(folder.accountId, mail), replyTo = mail.replyTo,
                        headers = limitHeaders(mail.headers), inlineParts = mail.inlineParts,
                        inReplyTo = mail.inReplyTo, references = mail.references, unannounced = announce && !mail.flags.read, complete = !mail.partsMissing,
                    ),
                )
                dao.insertBody(MailBodyEntity(id, mail.subject, "${mail.fromName} ${mail.fromAddress}".trim(), mail.text, mail.html))
                created += id
            }
        }
        db.folderDao().updateCursorsWithModSeq(
            folder.id, folder.uidValidity, folder.syncedUpTo, folder.backfillTo, folder.serverUidNext, folder.serverMessages,
            folder.flagsCheckedAt, folder.syncedAt, folder.highestModSeq, folder.flagsFullAt,
        )
        created
    }

    /**
     * Finds rows by (accountId, remoteId) in any folder and moves them here. Writes the folder's syncLink, syncedUpTo and
     * backfillTo in the same transaction. Returns created ids.
     */
    open suspend fun putAccountPage(folder: FolderEntity, mails: List<NewMail>, seenAt: Long, announce: Boolean = false): List<Long> = db.withTransaction {
        val dao = db.mailDao()
        if (db.folderDao().folder(folder.id) == null) return@withTransaction emptyList()
        val created = ArrayList<Long>()
        mails.forEach { mail ->
            val known = dao.byAccountRemote(folder.accountId, mail.remoteId)
            if (known != null) {
                if (known.folderId != folder.id) dao.moveTo(known.id, folder.id, mail.remoteId, seenAt) else dao.setSeenAt(known.id, seenAt)
                // The server delivers a known mail when it changed: a draft edited at the PC shows the new text.
                if (!mail.partial) {
                    // A list that failed must not wipe the parts the row has; with none, the row is asked again when opened.
                    updateContent(known, if (mail.partsMissing) mail.copy(attachments = known.attachments, inlineParts = known.inlineParts) else mail)
                    if (mail.partsMissing && known.attachments.isEmpty() && known.inlineParts.isEmpty()) dao.setIncomplete(known.id)
                }
                val read = if (mail.hasRead) mail.flags.read else known.read
                val starred = if (mail.hasStar) mail.flags.starred else known.starred
                if (known.read != read || known.starred != starred) setFlags(known, read, starred)
            } else if (mail.partial) {
                // Nothing to build a row from; the content comes with the next full item.
            } else {
                val id = dao.insertMail(
                    MailEntity(
                        accountId = folder.accountId, folderId = folder.id, remoteId = mail.remoteId, messageId = mail.messageId, gmailId = mail.gmailId,
                        subject = mail.subject, fromName = mail.fromName, fromAddress = mail.fromAddress, recipients = mail.recipients,
                        receivedAt = mail.receivedAt, preview = preview(mail.text), read = mail.flags.read, starred = mail.flags.starred,
                        attachments = mail.attachments, seenAt = seenAt, unannounced = announce && !mail.flags.read, threadKey = keyOf(folder.accountId, mail),
                        replyTo = mail.replyTo, headers = limitHeaders(mail.headers), inlineParts = mail.inlineParts,
                        inReplyTo = mail.inReplyTo, references = mail.references, complete = !mail.partsMissing,
                    ),
                )
                dao.insertBody(MailBodyEntity(id, mail.subject, "${mail.fromName} ${mail.fromAddress}".trim(), mail.text, mail.html))
                created += id
            }
        }
        db.folderDao().updateLinkCursors(folder.id, folder.syncLink, folder.syncedUpTo, folder.backfillTo)
        created
    }

    /** Marked, still unread and still in an inbox (waiting actions count), newest first. */
    open suspend fun unannounced(accountId: String): List<Long> = db.mailDao().unannouncedIds(accountId)

    /** The marks of these mails go; nothing else changes. */
    open suspend fun announced(mailIds: List<Long>) {
        // In parts: SQLite takes a limited number of values in one query.
        db.withTransaction { mailIds.chunked(900).forEach { db.mailDao().clearUnannounced(it) } }
    }

    /** The conversation of [mail]: looks up the key of the mails it answers among the stored ones of the same account. */
    private suspend fun keyOf(accountId: String, mail: NewMail): String? {
        val dao = db.mailDao()
        val ids = (listOfNotNull(mail.inReplyTo) + mail.references.asReversed()).distinct()
        val found = HashMap<String, String>()
        if (mail.serverThreadId.isNullOrEmpty()) for (id in ids) dao.threadKeyOf(accountId, id)?.let { found[id] = it }
        return threadKey(mail.serverThreadId, mail.references, mail.inReplyTo, mail.messageId) { found[it] }
    }

    private suspend fun updateContent(known: MailEntity, mail: NewMail) {
        val dao = db.mailDao()
        val headers = limitHeaders(mail.headers)
        val preview = preview(mail.text)
        val sender = "${mail.fromName} ${mail.fromAddress}".trim()
        val body = dao.bodyOf(known.id)
        val same = known.subject == mail.subject && known.fromName == mail.fromName && known.fromAddress == mail.fromAddress &&
            known.recipients == mail.recipients && known.receivedAt == mail.receivedAt && known.preview == preview &&
            known.attachments == mail.attachments && known.replyTo == mail.replyTo && known.headers == headers &&
            known.inlineParts == mail.inlineParts && known.inReplyTo == mail.inReplyTo && known.references == mail.references && known.threadKey == keyOf(known.accountId, mail) && body != null && body.text == mail.text && body.html == mail.html &&
            body.subject == mail.subject && body.sender == sender
        if (same) return
        dao.updateContent(
            known.id, mail.subject, mail.fromName, mail.fromAddress, mail.recipients, mail.receivedAt, preview, mail.attachments,
            keyOf(known.accountId, mail), mail.replyTo, headers, mail.inlineParts, mail.inReplyTo, mail.references,
        )
        if (body == null) dao.insertBody(MailBodyEntity(known.id, mail.subject, sender, mail.text, mail.html))
        else dao.updateBody(known.id, mail.subject, sender, mail.text, mail.html)
    }

    /**
     * A row from before schema 4 gets what the server delivers now: details, parts, text and HTML. Read, starred and
     * waiting actions stay as they are.
     */
    suspend fun completeMail(mailId: Long, mail: NewMail) {
        db.withTransaction {
            val known = db.mailDao().byId(mailId) ?: return@withTransaction
            val kept = if (mail.partsMissing) mail.copy(attachments = known.attachments, inlineParts = known.inlineParts) else mail
            updateContent(known, kept.copy(subject = mail.subject.ifEmpty { known.subject }))
            // Parts still not listed: stay incomplete, the next opening asks again.
            if (!mail.partsMissing) db.mailDao().setComplete(mailId)
        }
    }

    /**
     * The mail is in another folder now, under this id. Its waiting actions stay. If the target already holds a row with
     * this id, the row of [mailId] stays and takes over the actions of the other, as the action queue does.
     */
    suspend fun moveMail(mailId: Long, folderId: Long, remoteId: String) {
        db.withTransaction {
            val mail = db.mailDao().byId(mailId) ?: return@withTransaction
            if (db.folderDao().folder(folderId) == null) return@withTransaction
            db.mailDao().byRemote(folderId, remoteId)?.takeIf { it.id != mailId }?.let { twin ->
                db.pendingOpDao().moveOps(twin.id, mailId)
                db.pendingOpDao().failWaitingForMail(twin.id, OpReason.NOT_FOUND)
                db.mailDao().delete(twin.id)
            }
            db.mailDao().moveTo(mailId, folderId, remoteId, mail.seenAt)
        }
    }

    /** Waiting actions become FAILED/NOT_FOUND, then the row goes. */
    suspend fun removeMail(mailId: Long) {
        db.withTransaction {
            db.pendingOpDao().failWaitingForMail(mailId, OpReason.NOT_FOUND)
            db.mailDao().delete(mailId)
        }
    }

    /** One Gmail mail is one mail: the row and its copies in other labels change together. */
    private suspend fun setFlags(mail: MailEntity, read: Boolean, starred: Boolean) {
        val dao = db.mailDao()
        dao.setFlags(mail.id, read, starred)
        mail.gmailId?.let { dao.setFlagsOfCopies(mail.accountId, it, read, starred) }
    }

    /** [present]: every UID the server has from [fromUid] to [toUid]. Rows missing there are removed. */
    suspend fun reconcile(folderId: Long, fromUid: Long, toUid: Long, present: Map<Long, MailFlags>) {
        db.withTransaction {
            val dao = db.mailDao()
            for (mail in dao.inRange(folderId, fromUid, toUid)) {
                // Not a UID: not ours to judge.
                val uid = mail.remoteId?.toLongOrNull() ?: continue
                val flags = present[uid]
                when {
                    flags != null -> if (flags.read != mail.read || flags.starred != mail.starred) setFlags(mail, flags.read, flags.starred)
                    db.pendingOpDao().countForMail(mail.id) > 0 -> dao.detach(mail.id)
                    else -> dao.delete(mail.id)
                }
            }
        }
    }

    /**
     * The marks that changed on the server (CONDSTORE), by UID. Null as value: the mail is marked \Deleted and goes. A row with a
     * waiting action is detached instead of deleted, like in [reconcile].
     */
    suspend fun applyFlags(folderId: Long, changed: Map<Long, MailFlags?>) {
        db.withTransaction {
            val dao = db.mailDao()
            for ((uid, flags) in changed) {
                val mail = dao.byRemote(folderId, uid.toString()) ?: continue
                when {
                    flags != null -> if (flags.read != mail.read || flags.starred != mail.starred) setFlags(mail, flags.read, flags.starred)
                    db.pendingOpDao().countForMail(mail.id) > 0 -> dao.detach(mail.id)
                    else -> dao.delete(mail.id)
                }
            }
        }
    }

    /** [present]: the UIDs the server has from [fromUid] to [toUid]. Rows with a UID missing there go, like in [reconcile]. */
    suspend fun removeMissing(folderId: Long, fromUid: Long, toUid: Long, present: Set<Long>) {
        db.withTransaction {
            val dao = db.mailDao()
            for (mail in dao.inRange(folderId, fromUid, toUid)) {
                val uid = mail.remoteId?.toLongOrNull() ?: continue
                if (uid in present) continue
                if (db.pendingOpDao().countForMail(mail.id) > 0) dao.detach(mail.id) else dao.delete(mail.id)
            }
        }
    }

    /** Every row loses its remote id and the folder its cursors; the rows are matched again by [putPage]. */
    suspend fun startReload(folderId: Long, uidValidity: Long) {
        db.withTransaction {
            db.mailDao().detachAll(folderId)
            val folder = db.folderDao().folder(folderId) ?: return@withTransaction
            db.folderDao().updateCursors(folderId, uidValidity, null, null, null, null, null, folder.syncedAt)
            db.folderDao().forgetModSeq(folderId)
        }
    }

    /**
     * The account now points to another mailbox: its folders, mails and cursors are the old server's and go. The
     * account row stays. Waiting actions are never deleted; they fail, because their mails are gone.
     */
    suspend fun resetAccount(accountId: String) {
        db.withTransaction {
            db.pendingOpDao().failWaiting(accountId, OpReason.NOT_FOUND)
            for (folder in db.folderDao().folders(accountId)) db.folderDao().delete(folder.id)
            db.pop3MailDao().deleteAll(accountId)
        }
    }

    /** The lowest UID of the rows that have one; null if there is none. */
    suspend fun lowestUid(folderId: Long): Long? = db.mailDao().lowestUid(folderId)

    /** Rows of the folder that wait for a match after a reload. */
    suspend fun hasDetached(folderId: Long): Boolean = db.mailDao().detachedCount(folderId) > 0

    /** Detached rows with an action that still waits. */
    suspend fun detachedWithWaitingOps(folderId: Long): List<MailEntity> {
        val ops = db.pendingOpDao()
        return db.mailDao().detached(folderId).filter { mail -> ops.forMail(mail.id).any { it.state == OpState.WAITING } }
    }

    /** The actions of this mail cannot be sent: the mail is not clearly found. They stay as failed. */
    suspend fun failOps(mailId: Long) {
        db.withTransaction { db.pendingOpDao().forMail(mailId).forEach { db.pendingOpDao().fail(it.id, OpReason.NOT_FOUND) } }
    }

    /**
     * Drops rows still without remote id; other actions than a MOVE are settled. A waiting MOVE keeps its row and waits on:
     * the mail may be in its target already, which only the action queue finds out. Without any id it fails.
     */
    suspend fun finishReload(folderId: Long) {
        db.withTransaction {
            for (mail in db.mailDao().detached(folderId)) {
                val ops = db.pendingOpDao()
                // READ and STAR are moot, DELETE is reached.
                for (op in ops.forMail(mail.id)) {
                    if (op.state == OpState.FAILED) continue
                    if (op.type != OpType.MOVE) ops.delete(op.id)
                    else if (mail.messageId.isNullOrBlank() && mail.gmailId == null) ops.fail(op.id, OpReason.NOT_FOUND)
                }
                if (ops.countForMail(mail.id) == 0) db.mailDao().delete(mail.id)
            }
        }
    }
}

private val WHITESPACE = Regex("\\s+")

/** The first 200 characters of the text, white space collapsed. */
internal fun preview(text: String): String = text.take(20000).replace(WHITESPACE, " ").trim().take(200)
