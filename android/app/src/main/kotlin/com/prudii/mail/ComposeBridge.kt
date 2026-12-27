package com.prudii.mail

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.prudii.mail.compose.ComposeHost
import com.prudii.mail.compose.SenderAccount
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.looksFull
import com.prudii.mail.data.RecipientSuggestions
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.plainSignatureHtml
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal const val COMPOSE_CACHE = "compose"
private const val MAX_COPY_BYTES = 100L * 1024 * 1024
private val busy = Semaphore(2)

/** A name from outside is shown and stored: no control characters or slashes, not too long. */
internal fun cleanName(raw: String): String {
    val kept = raw.filter { !it.isISOControl() && it != '/' && it != '\\' }.trim()
    if (kept.length <= 120) return kept.ifBlank { "file" }
    // Too long: the middle goes, the ending (".pdf") stays.
    val dot = kept.lastIndexOf('.')
    val ext = if (dot > 0 && kept.length - dot <= 16) kept.substring(dot) else ""
    return (kept.take(120 - ext.length).trim() + ext).ifBlank { "file" }
}

/** Removes what a stopped run left in the cache: copies of picked files. */
internal fun clearComposeCache(context: Context) {
    File(context.cacheDir, COMPOSE_CACHE).deleteRecursively()
}

/** The answer of "Undo" after sending. */
internal enum class Undone { BACK, TOO_LATE }

/** Connects the writing screen with the drafts, the outbox and the accounts. Nothing here logs addresses, subjects or names. */
internal class ComposeBridge(private val context: Context, private val sync: AppSync) : ComposeHost {
    override fun draft(id: Long): Flow<DraftWithFiles?> = sync.drafts.draft(id)

    override fun accounts(): Flow<List<SenderAccount>> = sync.states.map { state -> state.accounts.map { senderOf(it.account) } }

    override suspend fun save(draft: DraftEntity): Boolean {
        val saved = sync.drafts.save(draft)
        if (saved) sync.settings.lastSender = draft.accountId
        return saved
    }

    override fun resume(draftId: Long) = sync.replies.resume(draftId)

    override suspend fun retryDraftFile(fileId: Long) = sync.replies.retry(fileId)

    override suspend fun accountSignatureHtml(accountId: String, kind: DraftKind): String? = withContext(Dispatchers.IO) {
        val sender = sync.settings.sender(accountId)
        // The HTML signature goes first; a plain-text one becomes a block just like it. The switch counts for both.
        if (sender.signatureOn(kind)) sync.signatures.html(accountId) ?: sender.signature.trim().takeIf { it.isNotEmpty() }?.let(::plainSignatureHtml) else null
    }

    override suspend fun draftSignature(draftId: Long): String? = withContext(Dispatchers.IO) { sync.drafts.signatureHtml(draftId) }

    override suspend fun setDraftSignature(draftId: Long, html: String?): Boolean =
        withContext(Dispatchers.IO) { sync.drafts.setSignatureHtml(draftId, html) }

    override suspend fun discard(draftId: Long): Boolean {
        return sync.drafts.discard(draftId)
    }

    private val recipients by lazy {
        RecipientSuggestions(sync.mail.db.mailDao(), {
            sync.states.first().accounts.flatMap { listOf(it.account.address, it.account.server.user) }
        })
    }

    override suspend fun suggestions(typed: String): List<Recipient> = recipients.suggest(typed)

    // A multi-select must not read and re-encode many pictures at once.
    override suspend fun addFile(draftId: Long, uri: Uri): AddResult = busy.withPermit { addOne(draftId, uri) }

    private suspend fun addOne(draftId: Long, uri: Uri): AddResult {
        val name = nameOf(uri)
        val mime = try {
            context.contentResolver.getType(uri)
        } catch (_: RuntimeException) {
            null
        } ?: "application/octet-stream"
        val dir = File(context.cacheDir, COMPOSE_CACHE)
        val temps = mutableListOf<File>()
        try {
            val copy = withContext(Dispatchers.IO) {
                dir.mkdirs()
                val target = File(dir, UUID.randomUUID().toString()).also { temps += it }
                try {
                    val input = try {
                        context.contentResolver.openInputStream(uri)
                    } catch (_: RuntimeException) {
                        null
                    } ?: throw IOException()
                    input.use { source -> target.outputStream().use { copyLimited(source, it) } }
                    target
                } catch (_: TooBig) {
                    null
                }
            } ?: return AddResult.TooLarge
            // A picture that cannot be cleaned of its location is never attached as it is.
            val img = try {
                prepareImage(copy, name, mime, shrink = true, folder = dir)?.also { if (it.file != copy) temps += it.file }
            } catch (_: UncleanImage) {
                return AddResult.Unreadable
            }
            val original = if (img != null && img.shrunk) {
                try {
                    prepareImage(copy, name, mime, shrink = false, folder = dir)?.also { if (it.file != copy) temps += it.file }
                } catch (_: UncleanImage) {
                    null
                }
            } else {
                null
            }
            val source = img?.file ?: copy
            val result = sync.drafts.addFile(draftId, img?.name ?: name, img?.mime ?: mime, original?.file) { out ->
                withContext(Dispatchers.IO) { source.inputStream().use { it.copyTo(out) } }
            }
            if (result is AddResult.Added && img != null && img.locationRemoved) {
                // False: the draft went into the outbox or away meanwhile; the file is not part of it, so the user is told.
                val marked = sync.mail.db.draftDao().file(result.fileId)?.let { sync.drafts.setFile(it.copy(locationRemoved = true)) }
                if (marked == false) return AddResult.Unreadable
            }
            return result
        } catch (e: IOException) {
            return if (e.looksFull()) AddResult.NoSpace else AddResult.Unreadable
        } catch (_: SecurityException) {
            return AddResult.Unreadable
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { temps.forEach { it.delete() } }
        }
    }

    private class TooBig : IOException()

    private suspend fun copyLimited(input: InputStream, out: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buffer)
            if (n < 0) return
            total += n
            if (total > MAX_COPY_BYTES) throw TooBig()
            out.write(buffer, 0, n)
        }
    }

    override suspend fun removeFile(fileId: Long) = sync.drafts.removeFile(fileId)

    override suspend fun useOriginal(fileId: Long, on: Boolean) {
        val row = sync.mail.db.draftDao().file(fileId) ?: return
        sync.drafts.setFile(row.copy(useOriginal = on))
    }

    override suspend fun send(draftId: Long): QueueMail = sync.outbox.queue(draftId)

    override suspend fun isQueued(draftId: Long): Boolean = sync.mail.db.outboxDao().byDraft(draftId) != null

    /**
     * "Undo": takes the mail out of the outbox so that the draft is editable again. [Undone.TOO_LATE]: the sender has taken it
     * (or it is gone); nothing changes and no second draft appears.
     */
    suspend fun undoSend(draftId: Long): Undone {
        val row = sync.mail.db.outboxDao().byDraft(draftId) ?: return Undone.TOO_LATE
        return if (sync.outbox.undo(row.id)) Undone.BACK else Undone.TOO_LATE
    }

    /**
     * Creates an empty draft. The sender is [preferred] if that account exists, else the one used last, else the first.
     * Null: there is no account.
     */
    suspend fun newDraft(preferred: String?, seed: (DraftEntity) -> DraftEntity = { it }): Long? {
        val accounts = sync.states.first().accounts.map { it.account }
        val sender = listOfNotNull(preferred, sync.settings.lastSender).firstNotNullOfOrNull { id -> accounts.find { it.id == id } }
            ?: accounts.firstOrNull() ?: return null
        return sync.drafts.create(
            seed(
                DraftEntity(
                    accountId = sender.id, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                    to = emptyList(), cc = emptyList(), bcc = emptyList(), subject = "",
                    text = "",
                    quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
                ),
            ),
        )
    }

    override suspend fun nameOf(uri: Uri): String = withContext(Dispatchers.IO) { nameFor(uri) }

    private fun nameFor(uri: Uri): String {
        val shown = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: RuntimeException) {
            null
        }
        return cleanName(shown.orEmpty())
    }

    private fun senderOf(account: com.prudii.mail.account.MailAccount) = SenderAccount(
        id = account.id, address = account.address.ifBlank { account.server.user }, title = account.title,
        color = account.color ?: ACCOUNT_COLORS.first(),
        canSend = account.server.kind == AccountKind.GMAIL || account.server.kind == AccountKind.OUTLOOK || account.smtp != null,
    )
}
