package com.prudii.mail.compose

import android.net.Uri
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

val ACCOUNT_A = SenderAccount("a", "ich@example.test", "Privat", 0xFF3B82F6.toInt(), true)
val ACCOUNT_B = SenderAccount("b", "arbeit@example.test", "Arbeit", 0xFF10B981.toInt(), true)

fun blankDraft(id: Long = 1, account: String = "a") = DraftEntity(
    id, account, DraftKind.NEW, null, null, emptyList(), emptyList(), emptyList(), emptyList(), "", "", null, null, 1, 1,
)

/** The database of the drafts in memory; a save is a change of the stored draft, as in the real store. */
class FakeComposeHost(draft: DraftEntity? = blankDraft(), accounts: List<SenderAccount> = listOf(ACCOUNT_A, ACCOUNT_B)) : ComposeHost {
    val stored = MutableStateFlow(draft?.let { DraftWithFiles(it, emptyList()) })
    val accountList = MutableStateFlow(accounts)
    val saves = mutableListOf<DraftEntity>()
    var failSaves = 0
    var saveAnswer = true
    var discarded = 0
    var failDiscard = false
    var added: AddResult = AddResult.Added(1)

    override fun draft(id: Long): Flow<DraftWithFiles?> = stored.map { if (it?.draft?.id == id) it else null }
    override fun accounts(): Flow<List<SenderAccount>> = accountList
    override suspend fun save(draft: DraftEntity): Boolean {
        if (failSaves > 0) { failSaves--; error("disk") }
        if (!saveAnswer) return false
        saves += draft
        stored.value = stored.value?.copy(draft = draft)
        return true
    }
    var discardAnswer = true
    override suspend fun discard(draftId: Long): Boolean {
        if (failDiscard) error("disk")
        if (!discardAnswer) return false
        discarded++
        stored.value = null
        return true
    }
    override suspend fun suggestions(typed: String): List<Recipient> = emptyList()
    val addedTo = mutableListOf<Long>()
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var nameGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    override suspend fun nameOf(uri: Uri): String { nameGate?.await(); return uri.lastPathSegment ?: "file" }
    override suspend fun addFile(draftId: Long, uri: Uri): AddResult {
        addedTo += draftId
        gate?.await()
        return added
    }
    val removed = mutableListOf<Long>()
    override suspend fun removeFile(fileId: Long) { removed += fileId }
    var queuedDespiteFailure = false
    override suspend fun isQueued(draftId: Long) = queuedDespiteFailure
    val originals = mutableListOf<Pair<Long, Boolean>>()
    val resumed = mutableListOf<Long>()
    val retried = mutableListOf<Long>()
    override fun resume(draftId: Long) { resumed += draftId }
    override suspend fun retryDraftFile(fileId: Long) { retried += fileId }

    override suspend fun useOriginal(fileId: Long, on: Boolean) { originals += fileId to on }
    val sent = mutableListOf<DraftWithFiles?>()
    var sendAnswer: QueueMail = QueueMail.Queued(1)
    var sendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var sendFails = false
    override suspend fun send(draftId: Long): QueueMail {
        // What the outbox would build the mail from: the stored draft at this moment.
        sent += stored.value
        sendGate?.await()
        if (sendFails) throw IllegalArgumentException("unusable address")
        return sendAnswer
    }

    val accountHtml = mutableMapOf<String, String>()
    var draftHtml: String? = null
    override suspend fun accountSignatureHtml(accountId: String, kind: DraftKind): String? = accountHtml[accountId]
    override suspend fun draftSignature(draftId: Long): String? = draftHtml
    var failSignature = false
    override suspend fun setDraftSignature(draftId: Long, html: String?): Boolean {
        if (failSignature) return false
        draftHtml = html
        return true
    }

    /** The account goes and takes its drafts with it. */
    fun removeAccount(id: String) {
        accountList.value = accountList.value.filter { it.id != id }
        stored.value = null
    }
}

fun file(id: Long, name: String, mime: String, bytes: Long, originalBytes: Long? = null, located: Boolean = false, useOriginal: Boolean = false) =
    com.prudii.mail.data.db.DraftFileEntity(
        id = id, draftId = 1, name = name, mime = mime, bytes = bytes, file = "f$id", originalFile = originalBytes?.let { "o$id" },
        originalBytes = originalBytes, useOriginal = useOriginal, locationRemoved = located, contentId = null,
        state = com.prudii.mail.data.db.FileState.READY, source = null,
    )
