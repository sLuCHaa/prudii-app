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
    override suspend fun discard(draftId: Long) { if (failDiscard) error("disk"); discarded++; stored.value = null }
    override suspend fun suggestions(typed: String): List<Recipient> = emptyList()
    override suspend fun addFile(draftId: Long, uri: Uri): AddResult = added
    override suspend fun removeFile(fileId: Long) = Unit
    override suspend fun useOriginal(fileId: Long, on: Boolean) = Unit
    override suspend fun send(draftId: Long): QueueMail = QueueMail.DraftGone

    /** The account goes and takes its drafts with it. */
    fun removeAccount(id: String) {
        accountList.value = accountList.value.filter { it.id != id }
        stored.value = null
    }
}
