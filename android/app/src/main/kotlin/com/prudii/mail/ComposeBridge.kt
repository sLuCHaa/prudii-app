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
import com.prudii.mail.data.RecipientSuggestions
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Connects the writing screen with the drafts, the outbox and the accounts. Nothing here logs addresses, subjects or names. */
internal class ComposeBridge(private val context: Context, private val sync: AppSync) : ComposeHost {
    override fun draft(id: Long): Flow<DraftWithFiles?> = sync.drafts.draft(id)

    override fun accounts(): Flow<List<SenderAccount>> = sync.states.map { state -> state.accounts.map { senderOf(it.account) } }

    override suspend fun save(draft: DraftEntity): Boolean {
        val saved = sync.drafts.save(draft)
        if (saved) sync.settings.lastSender = draft.accountId
        return saved
    }

    override suspend fun discard(draftId: Long) {
        sync.drafts.discard(draftId)
    }

    private val recipients by lazy {
        RecipientSuggestions(sync.mail.db.mailDao(), {
            sync.states.first().accounts.flatMap { listOf(it.account.address, it.account.server.user) }
        })
    }

    override suspend fun suggestions(typed: String): List<Recipient> = recipients.suggest(typed)

    override suspend fun addFile(draftId: Long, uri: Uri): AddResult {
        val name = withContext(Dispatchers.IO) { nameOf(uri) }
        val mime = try {
            context.contentResolver.getType(uri)
        } catch (_: RuntimeException) {
            null
        } ?: "application/octet-stream"
        return sync.drafts.addFile(draftId, name, mime) { out ->
            withContext(Dispatchers.IO) {
                val input = try {
                    context.contentResolver.openInputStream(uri)
                } catch (_: RuntimeException) {
                    null
                } ?: throw IOException()
                input.use { it.copyTo(out) }
            }
        }
    }

    override suspend fun removeFile(fileId: Long) = sync.drafts.removeFile(fileId)

    override suspend fun useOriginal(fileId: Long, on: Boolean) {
        val row = sync.mail.db.draftDao().file(fileId) ?: return
        sync.drafts.setFile(row.copy(useOriginal = on))
    }

    override suspend fun send(draftId: Long): QueueMail = sync.outbox.queue(draftId)

    /**
     * Creates an empty draft. The sender is [preferred] if that account exists, else the one used last, else the first.
     * Null: there is no account.
     */
    suspend fun newDraft(preferred: String?): Long? {
        val accounts = sync.states.first().accounts.map { it.account }
        val sender = listOfNotNull(preferred, sync.settings.lastSender).firstNotNullOfOrNull { id -> accounts.find { it.id == id } }
            ?: accounts.firstOrNull() ?: return null
        return sync.drafts.create(
            DraftEntity(
                accountId = sender.id, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = emptyList(), cc = emptyList(), bcc = emptyList(), subject = "", text = "",
                quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
    }

    private fun nameOf(uri: Uri): String {
        val shown = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: RuntimeException) {
            null
        }
        return shown?.takeIf { it.isNotBlank() } ?: "file"
    }

    private fun senderOf(account: com.prudii.mail.account.MailAccount) = SenderAccount(
        id = account.id, address = account.address.ifBlank { account.server.user }, title = account.title,
        color = account.color ?: ACCOUNT_COLORS.first(),
        canSend = account.server.kind == AccountKind.GMAIL || account.server.kind == AccountKind.OUTLOOK || account.smtp != null,
    )
}
