package com.prudii.mail.compose

import android.net.Uri
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.QueueMail
import com.prudii.mail.rules.mentionsAttachment
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val DRAFT_ID = "draftId"

/**
 * One draft being written. The saved state holds the draft id and nothing else: the text lives in the database, the model
 * keeps it for a turn of the screen. Saves 500 ms after the last change, at once on stop and on close. Nothing here logs.
 */
class ComposeViewModel(
    private val host: ComposeHost,
    val draftId: Long,
    saved: SavedStateHandle,
    /**
     * The signature that goes into a draft of this kind from this account; empty: none. A text that is only this counts as
     * empty, and a change of sender swaps it while it still stands unchanged at the end.
     */
    private val signature: (accountId: String, kind: DraftKind) -> String = { _, _ -> "" },
    private val clock: () -> Long = System::currentTimeMillis,
    private val saveDelayMillis: Long = 500,
) : ViewModel() {
    private val state = MutableStateFlow<ComposeUi>(ComposeUi.Loading)
    val ui: StateFlow<ComposeUi> = state.asStateFlow()

    private val ends = Channel<ComposeClosed>(Channel.BUFFERED)

    /** Tells once why the screen is to go. */
    val closing: Flow<ComposeClosed> = ends.receiveAsFlow()

    private var base: DraftEntity? = null
    private var dirty = false
    private var leaving = false
    private var saveJob: Job? = null
    private val saving = Mutex()

    init {
        saved[DRAFT_ID] = draftId
        host.resume(draftId)
        viewModelScope.launch {
            combine(host.draft(draftId), host.accounts()) { draft, accounts -> draft to accounts }.collect { (draft, accounts) ->
                apply(draft, accounts)
            }
        }
    }

    private suspend fun apply(draft: DraftWithFiles?, accounts: List<SenderAccount>) {
        if (leaving) return
        val current = state.value
        if (draft == null) {
            finish(if (current is ComposeUi.Editing) ComposeClosed.ACCOUNT_GONE else ComposeClosed.GONE)
            return
        }
        val form = (current as? ComposeUi.Editing)?.form
        val account = form?.accountId ?: draft.draft.accountId
        // After a restart the list may be empty for a moment: wait. A list that lacks the draft's account means it is gone.
        if (accounts.isEmpty()) return
        if (accounts.none { it.id == draft.draft.accountId }) {
            finish(ComposeClosed.ACCOUNT_GONE)
            return
        }
        // After a restart a mail that waits in the outbox looks like a draft: it is not one.
        if (current !is ComposeUi.Editing && queued()) {
            finish(ComposeClosed.SENT)
            return
        }
        base = draft.draft
        state.value = if (current is ComposeUi.Editing) {
            current.copy(files = draft.files, accounts = accounts)
        } else {
            val d = draft.draft
            val html = loadSignature(d.accountId, d.kind, d.text)
            ComposeUi.Editing(
                form = ComposeForm(
                    accountId = account,
                    to = TextFieldValue(recipientsText(d.to)), cc = TextFieldValue(recipientsText(d.cc)),
                    bcc = TextFieldValue(recipientsText(d.bcc)), subject = TextFieldValue(d.subject), body = TextFieldValue(d.text),
                    showCopies = d.cc.isNotEmpty() || d.bcc.isNotEmpty(),
                ),
                files = draft.files, accounts = accounts, savedAt = null, notice = null, focus = null,
                quote = d.quoteText, kind = d.kind, originalId = d.originalId, signatureHtml = html,
            )
        }
    }

    /** True once the user has left the HTML signature out of this mail: a change of sender does not bring it back. */
    private var signatureRemoved = false
    private val signatureLock = Mutex()

    /** The signature block of the draft: its own copy if there is one, else the account's, which is copied at once. Never throws. */
    private suspend fun loadSignature(accountId: String, kind: DraftKind, text: String): String? = try {
        val own = host.draftSignature(draftId)
        when {
            // An old draft carries its text signature in the text: it gets no second one.
            own == null && endsWithTextSignature(accountId, kind, text) -> null
            own == null -> host.accountSignatureHtml(accountId, kind)?.also { host.setDraftSignature(draftId, it) }
            own.isEmpty() -> null.also { signatureRemoved = true }
            else -> own
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun endsWithTextSignature(accountId: String, kind: DraftKind, text: String): Boolean {
        val old = signature(accountId, kind).trim()
        return old.isNotEmpty() && text.trimEnd().endsWith(old)
    }

    private fun swapHtmlSignature(accountId: String) {
        viewModelScope.launch {
            signatureLock.withLock {
                if (signatureRemoved) return@withLock
                val kind = (state.value as? ComposeUi.Editing)?.kind ?: return@withLock
                val html = try {
                    host.accountSignatureHtml(accountId, kind).also { host.setDraftSignature(draftId, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                state.update { if (it is ComposeUi.Editing && it.form.accountId == accountId) it.copy(signatureHtml = html) else it }
            }
        }
    }

    /** Leaves the HTML signature out of this mail only. */
    fun removeSignature() {
        if (sendStarted || leaving) return
        viewModelScope.launch {
            signatureLock.withLock {
                signatureRemoved = true
                state.update { if (it is ComposeUi.Editing) it.copy(signatureHtml = null) else it }
                val stored = try {
                    host.setDraftSignature(draftId, "")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (!stored) state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.SAVE_FAILED) else it }
            }
        }
    }

    /** Whether the mail sits in the outbox. A failing check says no. */
    private suspend fun queued(): Boolean = try {
        withContext(NonCancellable) { host.isQueued(draftId) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun hasStoredFiles(): Boolean = try {
        host.draft(draftId).first()?.files.orEmpty().isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }

    private fun finish(reason: ComposeClosed) {
        if (leaving) return
        leaving = true
        saveJob?.cancel()
        ends.trySend(reason)
    }

    private fun edit(change: (ComposeForm) -> ComposeForm) {
        if (leaving) return
        val current = state.value as? ComposeUi.Editing ?: return
        // While the mail is being queued, a late change would miss the outbox or be saved after it.
        if (current.sending) return
        val form = change(current.form)
        if (form == current.form) return
        state.value = current.copy(form = form, blocker = null)
        if (form.textsDiffer(current.form)) {
            dirty = true
            schedule()
        }
    }

    private fun ComposeForm.textsDiffer(other: ComposeForm) =
        accountId != other.accountId || to.text != other.to.text || cc.text != other.cc.text || bcc.text != other.bcc.text ||
            subject.text != other.subject.text || body.text != other.body.text

    private fun schedule() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(saveDelayMillis)
            flush()
        }
    }

    fun retryDraftFile(fileId: Long) {
        viewModelScope.launch { host.retryDraftFile(fileId) }
    }

    fun setTo(value: TextFieldValue) = edit { it.copy(to = value) }
    fun setCc(value: TextFieldValue) = edit { it.copy(cc = value) }
    fun setBcc(value: TextFieldValue) = edit { it.copy(bcc = value) }
    fun setSubject(value: TextFieldValue) = edit { it.copy(subject = value) }
    fun setBody(value: TextFieldValue) = edit { it.copy(body = value) }
    fun setAccount(id: String) {
        val kind = (state.value as? ComposeUi.Editing)?.kind ?: DraftKind.NEW
        val before = (state.value as? ComposeUi.Editing)?.form?.accountId
        edit { it.copy(accountId = id, body = swapSignature(it.body, signature(it.accountId, kind), "")) }
        if (before != null && before != id && (state.value as? ComposeUi.Editing)?.form?.accountId == id) swapHtmlSignature(id)
    }
    fun showCopies() = edit { it.copy(showCopies = true) }

    /** Recipients for what is typed in To, Cc or Bcc; a failing lookup gives none. */
    suspend fun suggest(typed: String): List<Recipient> = try {
        host.suggestions(typed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    fun focused(field: ComposeField) = state.update { if (it is ComposeUi.Editing) it.copy(focus = field) else it }

    /** True: nothing is left to save. A failing save is told to the user, the text stays. */
    private suspend fun flush(): Boolean = withContext(NonCancellable) {
        saving.withLock {
            val current = state.value as? ComposeUi.Editing ?: return@withLock true
            val stored = base ?: return@withLock true
            if (!dirty) return@withLock true
            dirty = false
            val form = current.form
            val draft = stored.copy(
                accountId = form.accountId, to = recipientsOf(form.to.text), cc = recipientsOf(form.cc.text),
                bcc = recipientsOf(form.bcc.text), subject = form.subject.text, text = form.body.text,
            )
            try {
                if (host.save(draft)) {
                    state.update { if (it is ComposeUi.Editing) it.copy(savedAt = clock(), notice = it.notice.takeUnless { n -> n == ComposeNotice.SAVE_FAILED }) else it }
                    true
                } else {
                    // In the outbox or gone: there is nothing to keep here.
                    finish(if (queued()) ComposeClosed.SENT else ComposeClosed.GONE)
                    true
                }
            } catch (e: CancellationException) {
                dirty = true
                throw e
            } catch (e: Exception) {
                dirty = true
                state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.SAVE_FAILED) else it }
                false
            }
        }
    }

    // Set at once on the main thread, before anything runs: a second tap or Ctrl+Enter finds it.
    private var sendStarted = false
    private var closeStarted = false

    fun dismissAsk() = state.update { if (it is ComposeUi.Editing) it.copy(askAttachment = false) else it }

    /**
     * Saves what is typed, queues the mail and closes the screen with [ComposeClosed.SENT]. A second call while this runs does
     * nothing. [withoutAttachment]: the user has answered "Anhang vergessen?" with "send".
     */
    fun send(withoutAttachment: Boolean = false) {
        if (sendStarted || leaving) return
        val current = state.value as? ComposeUi.Editing ?: return
        val form = current.form
        val account = current.accounts.firstOrNull { it.id == form.accountId }
        val draft = base?.copy(
            accountId = form.accountId, to = recipientsOf(form.to.text), cc = recipientsOf(form.cc.text),
            bcc = recipientsOf(form.bcc.text), subject = form.subject.text, text = form.body.text,
        )
        if (account == null || draft == null) {
            state.value = current.copy(notice = ComposeNotice.SEND_FAILED)
            return
        }
        val blocker = current.pending.firstOrNull()?.let {
            when (it.state) {
                PendingState.LOADING -> SendBlocker.FileLoading
                PendingState.FAILED -> SendBlocker.FileFailed
                PendingState.TOO_LARGE -> SendBlocker.TooLarge
            }
        } ?: sendBlocker(DraftWithFiles(draft, current.files), account)
        if (blocker != null) {
            state.value = current.copy(blocker = blocker, askAttachment = false)
            return
        }
        if (!withoutAttachment && current.files.isEmpty() && mentionsAttachment(ownText(form.body.text, form.accountId))) {
            state.value = current.copy(askAttachment = true, blocker = null)
            return
        }
        sendStarted = true
        saveJob?.cancel()
        state.value = current.copy(sending = true, blocker = null, askAttachment = false, notice = null)
        viewModelScope.launch { queue() }
    }

    /** What the user wrote: the text without the signature (the quote is not part of it). */
    private fun ownText(text: String, accountId: String): String {
        val kind = (state.value as? ComposeUi.Editing)?.kind ?: DraftKind.NEW
        val sig = signature(accountId, kind).trim()
        return if (sig.isEmpty()) text else text.replace(sig, "")
    }

    private fun unlock(notice: ComposeNotice) {
        sendStarted = false
        state.update { if (it is ComposeUi.Editing) it.copy(sending = false, notice = notice) else it }
    }

    private suspend fun queue() {
        // The save that may still be running is waited for (the lock), then the last text is stored.
        dirty = true
        if (!flush()) return unlock(ComposeNotice.SAVE_FAILED)
        if (leaving) return
        val result = try {
            withContext(NonCancellable) { host.send(draftId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return if (queued()) finish(ComposeClosed.SENT) else unlock(ComposeNotice.SEND_FAILED)
        }
        when (result) {
            is QueueMail.Queued, QueueMail.AlreadyQueued -> finish(ComposeClosed.SENT)
            QueueMail.DraftGone -> finish(ComposeClosed.GONE)
            QueueMail.NoSpace -> unlock(ComposeNotice.NO_SPACE)
        }
    }

    /** The screen goes out of sight: nothing may wait for the 500 ms. */
    fun onStop() {
        viewModelScope.launch {
            saveJob?.cancel()
            flush()
        }
    }

    fun close() {
        // While the mail is queued, "close" must not decide for it: the queue ends the screen.
        if (sendStarted || closeStarted) return
        closeStarted = true
        viewModelScope.launch {
            saveJob?.cancel()
            val current = state.value as? ComposeUi.Editing ?: return@launch finish(ComposeClosed.GONE)
            // A file that is still coming, or failed, or is too big, is something the user wanted: not an empty draft.
            val empty = current.pending.isEmpty() &&
                isEmptyDraft(current.form, current.files, signature(current.form.accountId, current.kind)) && !hasStoredFiles()
            if (empty) {
                leaving = true
                val done = try {
                    host.discard(draftId)
                } catch (e: CancellationException) {
                    leaving = false
                    closeStarted = false
                    throw e
                } catch (e: Exception) {
                    leaving = false
                    closeStarted = false
                    state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.SAVE_FAILED) else it }
                    return@launch
                }
                leaving = false
                finish(if (done) ComposeClosed.EMPTY else if (queued()) ComposeClosed.SENT else ComposeClosed.GONE)
            } else if (flush()) {
                finish(ComposeClosed.KEPT)
            } else {
                closeStarted = false
            }
        }
    }

    fun discard() {
        if (sendStarted) return
        viewModelScope.launch {
            saveJob?.cancel()
            leaving = true
            val done = try {
                host.discard(draftId)
            } catch (e: CancellationException) {
                leaving = false
                throw e
            } catch (e: Exception) {
                leaving = false
                state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.DISCARD_FAILED) else it }
                return@launch
            }
            leaving = false
            // Not deleted: the mail is in the outbox (it still goes out) or the draft was gone already.
            finish(if (done) ComposeClosed.DISCARDED else if (queued()) ComposeClosed.SENT else ComposeClosed.GONE)
        }
    }

    private var nextKey = 1L

    /** Takes a picked file into the draft; a row shows while it is copied and prepared. */
    fun addFile(uri: Uri) {
        if (sendStarted) return
        // The row is there at once: a send that follows sees the file coming, even before its name is known.
        val key = nextKey++
        setPending { it + PendingFile(key, "", uri, PendingState.LOADING) }
        viewModelScope.launch {
            val name = try {
                host.nameOf(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "file"
            }
            attach(key, name, uri)
        }
    }

    fun retryFile(key: Long) {
        if (sendStarted) return
        val row = (state.value as? ComposeUi.Editing)?.pending?.find { it.key == key } ?: return
        viewModelScope.launch { attach(key, row.name, row.uri) }
    }

    fun dropPending(key: Long) = setPending { list -> list.filterNot { it.key == key } }

    private suspend fun attach(key: Long, name: String, uri: Uri) {
        val loading = PendingFile(key, name, uri, PendingState.LOADING)
        setPending { list -> if (list.any { it.key == key }) list.map { if (it.key == key) loading else it } else list + loading }
        val result = try {
            host.addFile(draftId, uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AddResult.Unreadable
        }
        when (result) {
            is AddResult.Added -> dropPending(key)
            AddResult.TooLarge -> setPending { list -> list.map { if (it.key == key) it.copy(state = PendingState.TOO_LARGE) else it } }
            AddResult.Unreadable -> setPending { list -> list.map { if (it.key == key) it.copy(state = PendingState.FAILED) else it } }
            AddResult.NoSpace -> {
                dropPending(key)
                state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.NO_SPACE) else it }
            }
        }
    }

    private fun setPending(change: (List<PendingFile>) -> List<PendingFile>) =
        state.update { if (it is ComposeUi.Editing) it.copy(pending = change(it.pending)) else it }

    fun removeFile(fileId: Long) {
        if (sendStarted) return
        viewModelScope.launch { guarded { host.removeFile(fileId) } }
    }

    fun useOriginal(fileId: Long, on: Boolean) {
        if (sendStarted) return
        viewModelScope.launch { guarded { host.useOriginal(fileId, on) } }
    }

    fun dismissNotice() = state.update { if (it is ComposeUi.Editing) it.copy(notice = null) else it }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update { if (it is ComposeUi.Editing) it.copy(notice = ComposeNotice.UNREADABLE) else it }
        }
    }
}
