package com.prudii.mail.compose

import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import kotlinx.coroutines.flow.Flow

/**
 * One mail of the outbox as the page shows it. [recipients] and [subject] are for the screen only; nothing here is logged.
 * [asks]: the mail is unclear and the app has stopped looking, so the user decides.
 */
data class OutboxRow(
    val id: Long,
    val accountId: String,
    val account: String,
    val color: Int,
    val recipients: String,
    val subject: String,
    val state: OutboxState,
    val reason: OutboxReason?,
    val handedOver: Boolean,
    val attempts: Int,
    val notBefore: Long,
    val asks: Boolean,
) {
    override fun toString() = "OutboxRow(redacted)"
}

/** A draft that lies on this device and is not in the outbox. */
data class DraftRow(
    val id: Long,
    val accountId: String,
    val account: String,
    val color: Int,
    val recipients: String,
    val subject: String,
    val updatedAt: Long,
) {
    override fun toString() = "DraftRow(redacted)"
}

/** What the outbox page and the drafts page need from the app. Nothing may throw with addresses, subjects or texts. */
interface OutboxHost {
    fun outbox(): Flow<List<OutboxRow>>

    /** Without those in the outbox and without empty ones; newest first. */
    fun drafts(): Flow<List<DraftRow>>

    /** The id of the draft that can be edited now; null: the sender has the mail already (or it is gone), nothing changed. */
    suspend fun edit(id: Long): Long?

    /** False: the mail is being sent, nothing was deleted. */
    suspend fun discardMail(id: Long): Boolean
    suspend fun discardDraft(draftId: Long): Boolean
    suspend fun resend(id: Long)
    suspend fun arrived(id: Long)
    suspend fun refile(id: Long)

    /** "Ausblenden": the mail is done, only the entry goes. */
    suspend fun hide(id: Long)
}

/** The buttons of a row, in this order. */
enum class OutboxAction { EDIT, DELETE, ARRIVED, RESEND, OPEN_ACCOUNT, REFILE, HIDE }

/** The reasons whose fix is to send once more. */
private val RETRYABLE = setOf(OutboxReason.LOGIN, OutboxReason.NO_SERVER, OutboxReason.TOO_SLOW, OutboxReason.NO_ANSWER)
private val ACCOUNT_REASONS = setOf(OutboxReason.LOGIN, OutboxReason.NO_SERVER)

/** The buttons of a row. A mail that may be at the server has no "Edit": only the user can send it again. */
fun OutboxRow.actions(): List<OutboxAction> = when (state) {
    OutboxState.QUEUED -> if (handedOver) listOf(OutboxAction.DELETE) else listOf(OutboxAction.EDIT, OutboxAction.DELETE)
    OutboxState.SENDING -> emptyList()
    OutboxState.UNCERTAIN -> if (asks) listOf(OutboxAction.ARRIVED, OutboxAction.RESEND, OutboxAction.DELETE) else emptyList()
    OutboxState.FAILED -> buildList {
        add(OutboxAction.DELETE)
        add(OutboxAction.EDIT)
        if (reason in RETRYABLE) add(OutboxAction.RESEND)
        if (reason in ACCOUNT_REASONS) add(OutboxAction.OPEN_ACCOUNT)
    }
    OutboxState.SENT -> if (reason == OutboxReason.COPY) listOf(OutboxAction.REFILE, OutboxAction.HIDE) else emptyList()
}
