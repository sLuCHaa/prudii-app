package com.prudii.mail.data

import androidx.paging.PagingSource
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.data.db.AccountEntity

fun newMail(uid: Long, at: Long = uid, messageId: String? = "m$uid", gmailId: String? = null, read: Boolean = false, starred: Boolean = false, subject: String = "subject $uid", fromName: String = "from") = NewMail(
    remoteId = uid.toString(), messageId = messageId, gmailId = gmailId, subject = subject, fromName = fromName, fromAddress = "from@example.test",
    recipients = "to@example.test", receivedAt = at, flags = MailFlags(read, starred), attachments = emptyList(), text = "text $uid", html = null,
)

fun op(accountId: String, mailId: Long, type: OpType, value: Boolean? = null, state: OpState = OpState.WAITING) = PendingOpEntity(
    accountId = accountId, mailId = mailId, type = type, value = value, targetFolderId = null, revision = 1, started = false, attempts = 0,
    state = state, reason = null, notBefore = 0, createdAt = 0,
)

suspend fun AppDatabase.account(id: String) {
    accountDao().insertAccount(AccountEntity(id, AccountKind.IMAP, id, 0xFF3B82F6.toInt(), 0))
}

suspend fun MailStore.folder(db: AppDatabase, accountId: String, path: String = "INBOX", role: FolderRole = FolderRole.INBOX): FolderEntity =
    putFolders(accountId, db.folderDao().folders(accountId).map { RemoteFolder(it.path, it.name, it.role, it.selectable) } + RemoteFolder(path, path, role, true))
        .first { it.path == path }

suspend fun PagingSource<Int, MailRow>.all(): List<MailRow> =
    (load(PagingSource.LoadParams.Refresh(null, 200, false)) as PagingSource.LoadResult.Page).data
