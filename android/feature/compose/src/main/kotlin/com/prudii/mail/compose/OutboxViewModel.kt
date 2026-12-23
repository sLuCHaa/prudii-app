package com.prudii.mail.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface OutboxUi {
    data object Loading : OutboxUi
    data object Empty : OutboxUi
    data class Rows(val rows: List<OutboxRow>) : OutboxUi
}

/** BUSY: the sender has the mail already; nothing was changed. FAILED: the change did not work. */
enum class OutboxNotice { BUSY, FAILED }
enum class AskKind { DELETE, RESEND_UNCERTAIN }
data class Ask(val kind: AskKind, val id: Long)

/** A sent mail without a missing copy is done; the page shows only what needs the user or is still on its way. */
internal fun OutboxRow.shown(): Boolean = state != OutboxState.SENT || reason == OutboxReason.COPY

/** Nothing here logs or throws with addresses or subjects. */
class OutboxViewModel(private val host: OutboxHost) : ViewModel() {
    val ui: StateFlow<OutboxUi> = host.outbox().map { all ->
        val rows = all.filter { it.shown() }
        if (rows.isEmpty()) OutboxUi.Empty else OutboxUi.Rows(rows)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OutboxUi.Loading)

    private val ask = MutableStateFlow<Ask?>(null)
    val asking: StateFlow<Ask?> = ask
    private val said = MutableStateFlow<OutboxNotice?>(null)
    val notice: StateFlow<OutboxNotice?> = said
    private val open = Channel<Long>(Channel.BUFFERED)

    /** The draft to open after "Edit". */
    val opened: Flow<Long> = open.receiveAsFlow()

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                said.value = OutboxNotice.FAILED
            }
        }
    }

    fun edit(id: Long) = run {
        val draft = host.edit(id)
        if (draft == null) said.value = OutboxNotice.BUSY else open.send(draft)
    }

    fun askDelete(id: Long) { ask.value = Ask(AskKind.DELETE, id) }

    /** After a doubt the mail may be at the server: the user is told what a second send can mean. */
    fun askResend(row: OutboxRow) {
        if (row.state == OutboxState.UNCERTAIN) ask.value = Ask(AskKind.RESEND_UNCERTAIN, row.id) else run { host.resend(row.id) }
    }

    fun confirm() {
        val asked = ask.value ?: return
        ask.value = null
        run {
            when (asked.kind) {
                AskKind.DELETE -> if (!host.discardMail(asked.id)) said.value = OutboxNotice.BUSY
                AskKind.RESEND_UNCERTAIN -> host.resend(asked.id)
            }
        }
    }

    fun dismissAsk() { ask.value = null }
    fun arrived(id: Long) = run { host.arrived(id) }
    fun refile(id: Long) = run { host.refile(id) }
    fun hide(id: Long) = run { host.hide(id) }
    fun noticeShown() { said.value = null }
}

sealed interface DraftsUi {
    data object Loading : DraftsUi
    data object Empty : DraftsUi
    data class Rows(val rows: List<DraftRow>) : DraftsUi
}

class DraftsViewModel(private val host: OutboxHost) : ViewModel() {
    val ui: StateFlow<DraftsUi> = host.drafts().map { all ->
        val rows = all.sortedWith(compareByDescending<DraftRow> { it.updatedAt }.thenByDescending { it.id })
        if (rows.isEmpty()) DraftsUi.Empty else DraftsUi.Rows(rows)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DraftsUi.Loading)

    private val ask = MutableStateFlow<Long?>(null)
    val asking: StateFlow<Long?> = ask
    private val said = MutableStateFlow<OutboxNotice?>(null)
    val notice: StateFlow<OutboxNotice?> = said

    fun askDelete(draftId: Long) { ask.value = draftId }
    fun dismissAsk() { ask.value = null }
    fun noticeShown() { said.value = null }

    fun confirm() {
        val id = ask.value ?: return
        ask.value = null
        viewModelScope.launch {
            try {
                if (!host.discardDraft(id)) said.value = OutboxNotice.BUSY
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                said.value = OutboxNotice.FAILED
            }
        }
    }
}
