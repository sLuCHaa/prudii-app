package com.prudii.mail

import com.prudii.mail.account.MailAccount
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.SIGNATURE_FILE
import com.prudii.mail.rules.addSignatureDivider
import com.prudii.mail.rules.signatureText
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
import com.prudii.mail.ui.ComposeFont
import com.prudii.mail.ui.OUTGOING_LINE_HEIGHT
import com.prudii.mail.ui.composeStyled
import com.prudii.mail.ui.DEFAULT_COMPOSE_SIZE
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
    /** Font and size in pt of written mails. */
    private val typography: () -> Pair<ComposeFont, Int> = { ComposeFont.PRUDII to DEFAULT_COMPOSE_SIZE },
) {
    /** Null: the draft or the account is gone, or a file is not there. */
    private fun composed(
        account: MailAccount,
        draft: DraftEntity,
        files: List<DraftFileEntity>,
        messageId: String,
        date: Long,
        style: Pair<ComposeFont, Int>,
    ): ComposedMail? {
        val composedFiles = files.map { file ->
            val name = (if (file.useOriginal) file.originalFile else null) ?: file.file ?: return null
            if (file.state != FileState.READY) return null
            ComposedFile(File(File(draftsRoot, draft.id.toString()), name), file.name, file.mime, file.contentId)
        }
        // Order: text, signature, quote. The HTML signature (the draft's own copy; none or empty: no signature) also gets
        // a text version for the text part. The quote travels as text; with an HTML original also as HTML (inline images included).
        val dir = File(draftsRoot, draft.id.toString())
        val signature = signatureOf(dir)
        val inlineFiles = ArrayList<ComposedFile>()
        val signatureHtml = signature?.let { addSignatureDivider(cidImages(it, dir, inlineFiles)) }
        val head = if (signature == null) draft.text else draft.text + "\r\n\r\n-- \r\n" + signatureText(signature)
        val text = if (draft.quoteText.isNullOrEmpty()) head else head + "\r\n\r\n" + draft.quoteText
        val quote = draft.quoteHtml?.takeIf { it.isNotBlank() }
            ?: if (signatureHtml != null && !draft.quoteText.isNullOrBlank()) {
                "<blockquote style=\"white-space:pre-wrap\">" + escapeHtml(draft.quoteText!!).replace("\r\n", "\n") + "</blockquote>"
            } else null
        // A font or size other than the default makes the mail HTML (the text part stays as it is).
        val (font, sizePt) = style
        val styled = composeStyled(font, sizePt)
        val html = if (quote == null && signatureHtml == null && !styled) null else {
            val open = if (styled) "<div style=\"font-family:${font.stack};font-size:${sizePt}pt;line-height:$OUTGOING_LINE_HEIGHT\">" else "<div>"
            val written = open + escapeHtml(draft.text).replace("\r\n", "\n").replace("\n", "<br>") + "</div>"
            val block = if (signatureHtml != null) "<br><br><div>$signatureHtml</div>" else ""
            written + block + if (quote != null) "<br><br>$quote" else ""
        }
        // The in-app label of the account is not a sender name: From has the name the user set for sending, else the address.
        return ComposedMail(
            messageId = messageId, date = date, from = Recipient(sender(account), names(account.id).trim()),
            to = draft.to, cc = draft.cc, bcc = draft.bcc, subject = draft.subject,
            inReplyTo = draft.inReplyTo, references = draft.references, text = text, html = html, files = composedFiles + inlineFiles,
        )
    }

    private fun saveStyle(dir: File, style: Pair<ComposeFont, Int>) {
        try {
            dir.mkdirs()
            File(dir, STYLE_FILE).writeText(style.first.name + "\n" + style.second, Charsets.UTF_8)
        } catch (_: java.io.IOException) {
        }
    }

    /** Font and size fixed when the mail was queued; none saved: the settings now. */
    private fun savedStyle(dir: File): Pair<ComposeFont, Int> = try {
        val (name, size) = File(dir, STYLE_FILE).readText(Charsets.UTF_8).lines()
        ComposeFont.valueOf(name) to size.trim().toInt()
    } catch (_: Exception) {
        typography()
    }

    /** The draft's HTML signature; null: none, left out for this mail, or not readable. */
    private fun signatureOf(dir: File): String? = try {
        File(dir, SIGNATURE_FILE).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
    } catch (_: java.io.IOException) {
        null
    }

    /**
     * `data:` pictures become files of the draft folder, shown by cid:. The ID is the first 16 hex characters of the
     * SHA-256 of the bytes plus "@prudii", so the same picture is one part. A picture that cannot be read is left out.
     */
    private fun cidImages(html: String, dir: File, into: MutableList<ComposedFile>): String =
        DATA_IMAGE.replace(html) { m ->
            val kind = m.groupValues[2].lowercase().let { if (it == "jpg") "jpeg" else it }
            val bytes = try {
                java.util.Base64.getMimeDecoder().decode(m.groupValues[3])
            } catch (_: IllegalArgumentException) {
                return@replace ""
            }
            if (bytes.isEmpty()) return@replace ""
            val hex = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }
            val cid = "$hex@prudii"
            if (into.none { it.contentId == cid }) {
                val ext = if (kind == "jpeg") "jpg" else kind
                val file = File(dir, "sig-$hex.$ext")
                try {
                    dir.mkdirs()
                    if (!file.isFile || file.length() != bytes.size.toLong()) file.writeBytes(bytes)
                } catch (_: java.io.IOException) {
                    return@replace ""
                }
                into += ComposedFile(file, file.name, "image/$kind", cid)
            }
            "src=\"cid:$cid\""
        }

    /** The mail as it is written to the outbox file. Null if it cannot be built. */
    suspend fun forFile(draftId: Long, messageId: String): ((File) -> Unit)? {
        val draft = db.draftDao().byId(draftId) ?: return null
        val account = accounts(draft.accountId) ?: return null
        val style = typography()
        val mail = composed(account, draft, db.draftDao().files(draftId), messageId, clock(), style) ?: return null
        val outlook = account.server.kind == AccountKind.OUTLOOK
        // Font and size are fixed now: the sender builds the mail again later and must not follow a changed setting.
        return { target ->
            saveStyle(File(draftsRoot, draftId.toString()), style)
            target.outputStream().buffered().use { MimeBuilder.write(mail, withBcc = outlook, withFiles = true, out = it) } }
    }

    /** What the sender needs. Null: the draft, the account or a file is gone; the runner then fails the mail. */
    suspend fun outgoing(row: OutboxEntity): OutgoingMail? {
        val draft = db.draftDao().byId(row.draftId) ?: return null
        val account = accounts(row.accountId) ?: return null
        val files = db.draftDao().files(row.draftId)
        val mail = composed(account, draft, files, row.messageId, row.queuedAt, savedStyle(File(draftsRoot, draft.id.toString()))) ?: return null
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

private const val STYLE_FILE = "compose-style"

private val DATA_IMAGE =
    Regex("src\\s*=\\s*([\"'])data:image/(png|jpe?g|gif|webp);base64,([A-Za-z0-9+/=\\s]*)\\1", RegexOption.IGNORE_CASE)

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
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** The wait before a sent mail goes out; 0: at once. */
    private val undoMillis: () -> Long = { com.prudii.mail.sync.UNDO_MILLIS },
    /** [com.prudii.mail.sync.OutboxScheduler.now]. */
    private val wake: (delayMillis: Long) -> Unit,
) {
    /**
     * The mail is built and kept as a file; it goes out after the waiting time of the settings, so that "undo" still works.
     * A draft with a file that is not loaded yet, or one that is gone, is [QueueMail.DraftGone]: nothing is left out silently.
     */
    suspend fun queue(draftId: Long): QueueMail = withContext(dispatcher) {
        val draft = db.draftDao().byId(draftId) ?: return@withContext QueueMail.DraftGone
        val account = accounts(draft.accountId) ?: return@withContext QueueMail.DraftGone
        val messageId = newMessageId(sender(account))
        val write = mails.forFile(draftId, messageId) ?: return@withContext QueueMail.DraftGone
        val delay = undoMillis()
        val result = store.queue(draftId, messageId, delay) { write(it) }
        if (result is QueueMail.Queued) {
            delays[draftId] = delay
            wake(delay)
        }
        result
    }

    private val delays = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /** The wait [queue] used for this draft (what the undo bar shows); null: not queued by this run. Read once. */
    fun takeDelay(draftId: Long): Long? = delays.remove(draftId)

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
