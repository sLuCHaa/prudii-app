package com.prudii.mail

import com.prudii.mail.account.MailAccount
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.OutboxStore
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.FileState
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.mail.send.ComposedFile
import com.prudii.mail.mail.send.ComposedMail
import com.prudii.mail.mail.send.MimeBuilder
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.newMessageId
import com.prudii.mail.rules.Recipient
import com.prudii.mail.sync.UNDO_MILLIS
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Builds the mail of a draft. [queue] and the runner use the same code, so the file that was written at "send" and what the
 * sender hands to the server never differ. Nothing here logs or throws with addresses, subjects or texts.
 */
internal class OutboxMails(
    private val db: AppDatabase,
    private val accounts: (String) -> MailAccount?,
    private val outboxRoot: File,
    private val draftsRoot: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The name in From of an account ("Name beim Senden"); empty: only the address. Never logged. */
    private val names: (accountId: String) -> String = { "" },
) {
    /** Null: the draft or the account is gone, or a file is not there. */
    private fun composed(
        account: MailAccount,
        draft: DraftEntity,
        files: List<DraftFileEntity>,
        messageId: String,
        date: Long,
    ): ComposedMail? {
        val composedFiles = files.map { file ->
            val name = (if (file.useOriginal) file.originalFile else null) ?: file.file ?: return null
            if (file.state != FileState.READY) return null
            ComposedFile(File(File(draftsRoot, draft.id.toString()), name), file.name, file.mime, file.contentId)
        }
        // The quote travels as text below the answer; with an HTML original also as HTML (inline images included).
        val text = if (draft.quoteText.isNullOrEmpty()) draft.text else draft.text + "\r\n\r\n" + draft.quoteText
        val html = draft.quoteHtml?.takeIf { it.isNotBlank() }?.let { quote ->
            "<div>" + escapeHtml(draft.text).replace("\r\n", "\n").replace("\n", "<br>") + "</div><br><br>" + quote
        }
        // The in-app label of the account is not a sender name: From has the name the user set for sending, else the address.
        return ComposedMail(
            messageId = messageId, date = date, from = Recipient(sender(account), names(account.id).trim()),
            to = draft.to, cc = draft.cc, bcc = draft.bcc, subject = draft.subject,
            inReplyTo = draft.inReplyTo, references = draft.references, text = text, html = html, files = composedFiles,
        )
    }

    /** The mail as it is written to the outbox file. Null if it cannot be built. */
    suspend fun forFile(draftId: Long, messageId: String): ((File) -> Unit)? {
        val draft = db.draftDao().byId(draftId) ?: return null
        val account = accounts(draft.accountId) ?: return null
        val mail = composed(account, draft, db.draftDao().files(draftId), messageId, clock()) ?: return null
        val outlook = account.server.kind == AccountKind.OUTLOOK
        return { target -> target.outputStream().buffered().use { MimeBuilder.write(mail, withBcc = outlook, withFiles = true, out = it) } }
    }

    /** What the sender needs. Null: the draft, the account or a file is gone; the runner then fails the mail. */
    suspend fun outgoing(row: OutboxEntity): OutgoingMail? {
        val draft = db.draftDao().byId(row.draftId) ?: return null
        val account = accounts(row.accountId) ?: return null
        val files = db.draftDao().files(row.draftId)
        val mail = composed(account, draft, files, row.messageId, row.queuedAt) ?: return null
        val outlook = account.server.kind == AccountKind.OUTLOOK
        val to = (draft.to + draft.cc + draft.bcc).map { it.address }.distinctBy { it.lowercase() }
        return OutgoingMail(
            accountId = row.accountId, messageId = row.messageId, from = sender(account), recipients = to,
            bcc = draft.bcc.map { it.address }, source = File(outboxRoot, row.source), files = mail.files,
            writeSlim = { out -> MimeBuilder.write(mail, withBcc = outlook, withFiles = false, out = out) },
            remoteId = row.remoteId, remoteReady = row.remoteReady,
        )
    }
}

private fun escapeHtml(text: String) =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** The address mails go out from; an account without its own address uses the login name. */
private fun sender(account: MailAccount) = account.address.ifBlank { account.server.user }

/** What the screens do with the outbox. Every call that makes a mail due wakes the sender. */
class OutboxBridge internal constructor(
    private val db: AppDatabase,
    private val store: OutboxStore,
    private val mails: OutboxMails,
    private val accounts: (String) -> MailAccount?,
    /** [com.prudii.mail.sync.OutboxScheduler.now]. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val wake: (delayMillis: Long) -> Unit,
) {
    /**
     * The mail is built and kept as a file; it goes out after [UNDO_MILLIS], so that "undo" still works.
     * A draft with a file that is not loaded yet, or one that is gone, is [QueueMail.DraftGone]: nothing is left out silently.
     */
    suspend fun queue(draftId: Long): QueueMail = withContext(dispatcher) {
        val draft = db.draftDao().byId(draftId) ?: return@withContext QueueMail.DraftGone
        val account = accounts(draft.accountId) ?: return@withContext QueueMail.DraftGone
        val messageId = newMessageId(sender(account))
        val write = mails.forFile(draftId, messageId) ?: return@withContext QueueMail.DraftGone
        val result = store.queue(draftId, messageId, UNDO_MILLIS) { write(it) }
        if (result is QueueMail.Queued) wake(UNDO_MILLIS)
        result
    }

    fun items(): Flow<List<OutboxItem>> = store.all()

    /** True: nothing was sent and the draft is back. */
    suspend fun undo(id: Long): Boolean = withContext(dispatcher) { store.backToDraft(id) }

    /** "Erneut senden". */
    suspend fun resend(id: Long) {
        if (store.resend(id)) wake(0)
    }

    suspend fun retryCopy(id: Long) {
        store.retryCopy(id)
        wake(0)
    }

    /** The copy in Sent is given up: the mail is done. */
    suspend fun hide(id: Long) = store.filed(id)

    /** The user says it has arrived. */
    suspend fun arrived(id: Long) {
        if (store.arrived(id)) wake(0)
    }

    suspend fun discard(id: Long): Boolean = withContext(dispatcher) { store.discard(id) }

    /** The id of the draft that is editable again; null if the mail cannot be edited now. */
    suspend fun edit(id: Long): Long? = withContext(dispatcher) {
        val row = db.outboxDao().byId(id) ?: return@withContext null
        if (store.backToDraft(id)) row.draftId else null
    }

    suspend fun isSending(): Boolean = store.isSending()
}
