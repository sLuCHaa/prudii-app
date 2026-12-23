package com.prudii.mail

import com.prudii.mail.compose.DraftRow
import com.prudii.mail.compose.OutboxHost
import com.prudii.mail.compose.OutboxRow
import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.asks
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** How many mails wait in the outbox and how many drafts lie on this device; [trouble] mails failed or ask the user. */
internal data class BoxCounts(val outbox: Int = 0, val drafts: Int = 0, val trouble: Int = 0)

/** A failing read gives empty counts instead of an error in the start page. */
internal fun Flow<BoxCounts>.guarded(): Flow<BoxCounts> = catch { emit(BoxCounts()) }

private const val TICK_MILLIS = 60_000L

/**
 * The outbox page and the drafts page, and the numbers of the folder menu, on top of the outbox and the drafts of the app.
 * Nothing here logs or throws with addresses, subjects or texts.
 */
internal class BoxScreens(private val sync: AppSync, private val clock: () -> Long, private val tickMillis: Long = TICK_MILLIS) : OutboxHost {
    /** Whether a mail asks depends on the time, so the rows are worked out again now and then. */
    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(clock())
            kotlinx.coroutines.delay(tickMillis)
        }
    }

    private fun names(): Flow<Map<String, Pair<String, Int>>> = sync.states.map { state ->
        state.accounts.associate { it.account.id to (it.account.title to (it.account.color ?: ACCOUNT_COLORS.first())) }
    }.distinctUntilChanged()

    private fun outboxRows(): Flow<List<OutboxRow>> = combine(sync.outbox.items(), names(), ticks) { items, accounts, now ->
        items.filter { it.shown() }.map { item -> item.row(accounts[item.mail.accountId], now) }
    }.distinctUntilChanged()

    // A row that cannot be read must not take the start page down: the page shows nothing then.
    override fun outbox(): Flow<List<OutboxRow>> = outboxRows().catch { emit(emptyList()) }

    private fun draftRows(): Flow<List<DraftRow>> =
        combine(sync.drafts.openDrafts(), names(), sync.settings.changes) { drafts, accounts, _ ->
            drafts.filterNot { it.isEmpty() }.map { it.row(accounts[it.draft.accountId]) }
        }.distinctUntilChanged()

    override fun drafts(): Flow<List<DraftRow>> = draftRows().catch { emit(emptyList()) }

    /** What the folder menu and the banner of the inbox show. */
    fun counts(): Flow<BoxCounts> = combine(outboxRows(), draftRows()) { mails, drafts ->
        BoxCounts(
            mails.size, drafts.size,
            mails.count { it.state == OutboxState.FAILED || (it.state == OutboxState.UNCERTAIN && it.asks) },
        )
    }.distinctUntilChanged().guarded()

    override suspend fun edit(id: Long): Long? = sync.outbox.edit(id)
    override suspend fun discardMail(id: Long): Boolean = sync.outbox.discard(id)
    override suspend fun discardDraft(draftId: Long): Boolean = sync.drafts.discard(draftId)
    override suspend fun resend(id: Long) = sync.outbox.resend(id)
    override suspend fun arrived(id: Long) = sync.outbox.arrived(id)
    override suspend fun refile(id: Long) = sync.outbox.retryCopy(id)
    override suspend fun hide(id: Long) = sync.outbox.hide(id)

    /** A sent mail is done, unless its copy in "Sent" is missing. */
    private fun OutboxItem.shown() = mail.state != OutboxState.SENT || mail.reason == OutboxReason.COPY

    private fun OutboxItem.row(account: Pair<String, Int>?, now: Long) = OutboxRow(
        id = mail.id, accountId = mail.accountId, account = account?.first.orEmpty(), color = account?.second ?: ACCOUNT_COLORS.first(),
        recipients = recipients.shown(), subject = subject, state = mail.state, reason = mail.reason, handedOver = mail.handedOver,
        attempts = mail.attempts, notBefore = mail.notBefore, asks = asks(now),
    )

    private fun DraftWithFiles.row(account: Pair<String, Int>?) = DraftRow(
        id = draft.id, accountId = draft.accountId, account = account?.first.orEmpty(), color = account?.second ?: ACCOUNT_COLORS.first(),
        recipients = (draft.to + draft.cc + draft.bcc).shown(), subject = draft.subject, updatedAt = draft.updatedAt,
    )

    /** Only a signature, or nothing: there is nothing to keep. A reply has its quote below, which is not the user's text. */
    private fun DraftWithFiles.isEmpty(): Boolean {
        if (files.isNotEmpty()) return false
        if (draft.to.isNotEmpty() || draft.cc.isNotEmpty() || draft.bcc.isNotEmpty() || draft.subject.isNotBlank()) return false
        val text = draft.text.trim()
        if (text.isEmpty()) return true
        val signature = sync.settings.sender(draft.accountId).signatureFor(draft.kind).trim()
        return signature.isNotEmpty() && text == signature
    }
}

private fun List<Recipient>.shown() = joinToString(", ") { it.name.ifBlank { it.address } }
