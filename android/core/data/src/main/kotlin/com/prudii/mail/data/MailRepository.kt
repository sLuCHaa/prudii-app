package com.prudii.mail.data

import androidx.paging.PagingSource
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class MailRow(
    val id: Long, val accountId: String, val accountColor: Int, val fromName: String, val fromAddress: String, val subject: String, val preview: String,
    val receivedAt: Long, val read: Boolean, val starred: Boolean, val hasAttachments: Boolean,
)
sealed interface MailScope {
    data class Folder(val id: Long) : MailScope
    data class AllOf(val role: FolderRole) : MailScope
    data class Starred(val accountId: String?) : MailScope
}
enum class MailFilter { ALL, UNREAD, STARRED, ATTACHMENTS }
data class FolderRow(
    val id: Long, val accountId: String, val name: String, val role: FolderRole, val unread: Int, val syncedAt: Long?, val loading: Boolean,
    /** As of the last fetch, the server has no mail that is not stored here. False also if that is not known. */
    val complete: Boolean,
)
data class MailText(val row: MailRow, val recipients: String, val text: String, val attachments: List<AttachmentInfo>)
data class FailedOp(val id: Long, val type: OpType, val reason: OpReason, val subject: String, val accountName: String)

/** Reading side, for the screens. Pending actions are already applied. */
class MailRepository(private val db: AppDatabase) {
    fun mails(scope: MailScope, filter: MailFilter): PagingSource<Int, MailRow> = when (scope) {
        is MailScope.Folder -> db.mailDao().folderList(scope.id, filter.ordinal)
        is MailScope.AllOf -> db.mailDao().roleList(scope.role, filter.ordinal)
        is MailScope.Starred -> db.mailDao().starredList(scope.accountId, filter.ordinal)
    }
    fun folders(): Flow<List<FolderRow>> = db.folderDao().rows()
    fun accounts(): Flow<List<AccountEntity>> = db.accountDao().accountsFlow()
    fun mail(id: Long): Flow<MailText?> = db.mailDao().detail(id).map { d ->
        d?.let {
            MailText(
                MailRow(it.id, it.accountId, it.accountColor, it.fromName, it.fromAddress, it.subject, it.preview, it.receivedAt, it.read, it.starred, it.hasAttachments),
                it.recipients, it.text, it.attachments,
            )
        }
    }
    fun failedOps(): Flow<List<FailedOp>> = db.pendingOpDao().failed()
}
