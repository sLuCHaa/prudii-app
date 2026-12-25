package com.prudii.mail.data

import androidx.paging.PagingSource
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailDetailRow
import com.prudii.mail.data.db.MailSortSql
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

data class MailRow(
    val id: Long, val accountId: String, val accountColor: Int, val fromName: String, val fromAddress: String, val subject: String, val preview: String,
    val receivedAt: Long, val read: Boolean, val starred: Boolean, val hasAttachments: Boolean,
    /** The kind of folder the mail lies in. */
    val folder: FolderRole,
)
sealed interface MailScope {
    data class Folder(val id: Long) : MailScope
    data class AllOf(val role: FolderRole) : MailScope
    data class Starred(val accountId: String?) : MailScope
}
enum class MailFilter { ALL, UNREAD, STARRED, ATTACHMENTS }
/** The order of a list. A subject is sorted without "Re:", "Fwd:", "AW:" and "WG:". */
enum class MailSort { DATE_DESC, DATE_ASC, SENDER_ASC, SENDER_DESC, SUBJECT_ASC, SUBJECT_DESC }
data class FolderRow(
    val id: Long, val accountId: String, val name: String, val role: FolderRole, val unread: Int, val syncedAt: Long?, val loading: Boolean,
    /** As of the last fetch, the server has no mail that is not stored here. False also if that is not known. */
    val complete: Boolean,
    /** All mails in the folder that are shown, read or not. */
    val total: Int = 0,
    /** Starred mails of the folder that the list of starred mails shows. */
    val starred: Int = 0,
    /** The path on the server, which is the same for a folder in every database. Empty if not known. */
    val path: String = "",
)
data class MailText(val row: MailRow, val recipients: String, val text: String, val attachments: List<AttachmentInfo>)
data class FailedOp(
    val id: Long, val type: OpType, val reason: OpReason, val subject: String, val accountId: String, val accountName: String,
    /** What READ and STAR wanted to set. */
    val value: Boolean?,
    /** What holds for READ and STAR without the action, as the server last showed it. */
    val serverValue: Boolean?,
    /** Where the mail lies, and will be seen again without the action. */
    val sourceRole: FolderRole?, val sourceName: String?,
    /** Where MOVE wanted to bring it. Null if that folder is gone. */
    val targetRole: FolderRole?, val targetName: String?,
) {
    /** An action may outlive its mail. */
    val mailExists: Boolean get() = sourceRole != null
}

private fun Boolean.toInt() = if (this) 1 else 0

/** Below what every SQLite version takes in one query. */
private const val IDS = 900

/** Reading side, for the screens. Pending actions are already applied. */
class MailRepository(private val db: AppDatabase) {
    fun mails(scope: MailScope, filter: MailFilter, hideStarred: Boolean = false, sort: MailSort = MailSort.DATE_DESC): PagingSource<Int, MailRow> =
        if (sort != MailSort.DATE_DESC) db.mailDao().sortedList(MailSortSql.list(scope, filter.ordinal, hideStarred.toInt(), sort))
        else when (scope) {
        is MailScope.Folder -> db.mailDao().folderList(scope.id, filter.ordinal, hideStarred.toInt())
        is MailScope.AllOf -> db.mailDao().roleList(scope.role, filter.ordinal, hideStarred.toInt())
        is MailScope.Starred -> db.mailDao().starredList(scope.accountId, filter.ordinal)
    }
    internal fun searchSource(input: String, filter: SearchFilter): PagingSource<Int, MailRow> {
        val dao = db.mailDao()
        val unread = if (filter.unread) 1 else 0
        val files = if (filter.withFiles) 1 else 0
        val match = ftsQuery(input)
        return if (match == null) dao.searchLike("\u0000", "%", "%", filter.from, filter.accountId, filter.since, unread, files)
        else if (needsLike(input)) likePatterns(input).let { dao.searchLike(it[0], it[1], it[2], filter.from, filter.accountId, filter.since, unread, files) }
        else dao.searchFts(match, filter.from, filter.accountId, filter.since, unread, files)
    }
    /** [hideStarred]: the unread count of an inbox leaves out the starred mails, as its list does. */
    fun folders(hideStarred: Boolean = false): Flow<List<FolderRow>> = db.folderDao().rows(hideStarred.toInt())
    fun accounts(): Flow<List<AccountEntity>> = db.accountDao().accountsFlow()
    fun mail(id: Long): Flow<MailText?> = db.mailDao().detail(id).map { d ->
        d?.let {
            MailText(
                MailRow(it.id, it.accountId, it.accountColor, it.fromName, it.fromAddress, it.subject, it.preview, it.receivedAt, it.read, it.starred, it.hasAttachments, it.folder),
                it.recipients, it.text, it.attachments,
            )
        }
    }
    /** Everything the reader shows; null if the mail is gone or waits to be moved. */
    fun detail(id: Long): Flow<MailDetailRow?> = db.mailDao().detail(id)
    /** The other mails of the conversation, oldest first. */
    fun thread(id: Long): Flow<List<MailRow>> = db.mailDao().thread(id)
    /** The mail next to [id] in the list of its folder: [older] below it, else above it. Null at the end. */
    suspend fun neighbour(id: Long, older: Boolean): Long? = if (older) db.mailDao().olderThan(id) else db.mailDao().newerThan(id)
    /** The mail next to [id] in the list [scope] shows with [filter], in the same order: [older] below it, else above it. Null at the end. */
    suspend fun neighbour(id: Long, older: Boolean, scope: MailScope, filter: MailFilter, hideStarred: Boolean = false, sort: MailSort = MailSort.DATE_DESC): Long? {
        val dao = db.mailDao()
        if (sort != MailSort.DATE_DESC) return dao.sortedNeighbour(MailSortSql.neighbour(id, older, scope, filter.ordinal, hideStarred.toInt(), sort))
        val f = filter.ordinal
        val h = hideStarred.toInt()
        return when (scope) {
            is MailScope.Folder -> if (older) dao.olderInFolder(id, scope.id, f, h) else dao.newerInFolder(id, scope.id, f, h)
            is MailScope.AllOf -> if (older) dao.olderInRole(id, scope.role, f, h) else dao.newerInRole(id, scope.role, f, h)
            // The starred list has no neighbour of its own yet: the folder of the mail stands in.
            is MailScope.Starred -> neighbour(id, older)
        }
    }
    /** Those of the mails that are seen somewhere, in no order. */
    fun rows(ids: Set<Long>): Flow<List<MailRow>> =
        if (ids.isEmpty()) flowOf(emptyList())
        else combine(ids.chunked(IDS).map { db.mailDao().rows(it) }) { parts -> parts.flatMap { it } }
    fun failedOps(): Flow<List<FailedOp>> = db.pendingOpDao().failed()
}
