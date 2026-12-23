package com.prudii.mail.compose

import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

fun mailRow(
    id: Long,
    state: OutboxState,
    reason: OutboxReason? = null,
    handedOver: Boolean = false,
    attempts: Int = 0,
    asks: Boolean = false,
    subject: String = "Betreff $id",
    notBefore: Long = 0,
    account: String = "Privat",
) = OutboxRow(id, "a", account, 0xFF3B82F6.toInt(), "an$id@example.test", subject, state, reason, handedOver, attempts, notBefore, asks)

fun draftRow(id: Long, subject: String = "Entwurf $id", updatedAt: Long = id) =
    DraftRow(id, "a", "Privat", 0xFF3B82F6.toInt(), "an$id@example.test", subject, updatedAt)

class FakeOutboxHost(rows: List<OutboxRow> = emptyList(), drafts: List<DraftRow> = emptyList()) : OutboxHost {
    val mails = MutableStateFlow(rows)
    val draftList = MutableStateFlow(drafts)
    val calls = mutableListOf<String>()
    var editAnswer: Long? = 77
    var discardAnswer = true

    override fun outbox(): Flow<List<OutboxRow>> = mails
    override fun drafts(): Flow<List<DraftRow>> = draftList
    override suspend fun edit(id: Long): Long? { calls += "edit:$id"; return editAnswer?.also { mails.value = mails.value.filter { r -> r.id != id } } }
    override suspend fun discardMail(id: Long): Boolean {
        calls += "discard:$id"
        if (discardAnswer) mails.value = mails.value.filter { it.id != id }
        return discardAnswer
    }
    override suspend fun discardDraft(draftId: Long): Boolean {
        calls += "discardDraft:$draftId"
        if (discardAnswer) draftList.value = draftList.value.filter { it.id != draftId }
        return discardAnswer
    }
    override suspend fun resend(id: Long) { calls += "resend:$id" }
    override suspend fun arrived(id: Long) { calls += "arrived:$id" }
    override suspend fun refile(id: Long) { calls += "refile:$id" }
    override suspend fun hide(id: Long) { calls += "hide:$id" }
}
