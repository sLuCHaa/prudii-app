package com.prudii.mail.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import java.io.File

fun openTestDb(name: String = "test.db"): AppDatabase {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.deleteDatabase(name)
    return Room.databaseBuilder(context, AppDatabase::class.java, name)
        .allowMainThreadQueries()
        .build()
}

suspend fun AppDatabase.seedAccount(id: String, name: String = id) {
    val dao = accountDao()
    dao.insertAccount(AccountEntity(id, AccountKind.IMAP, name, 0xFF3B82F6.toInt(), 0))
    val folderId = dao.insertFolder(folder(id, "INBOX"))
    val mailId = dao.insertMail(mail(id, folderId, "1"))
    dao.insertBody(MailBodyEntity(mailId, "subject $id", "sender $id", "text $id", null))
    dao.insertOp(PendingOpEntity(accountId = id, mailId = mailId, type = OpType.READ, value = true, targetFolderId = null,
        revision = 1, started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0))
}

fun folder(accountId: String, path: String) = FolderEntity(
    accountId = accountId, path = path, name = path, role = FolderRole.INBOX, selectable = true,
    uidValidity = null, syncedUpTo = null, backfillTo = null, serverUidNext = null, serverMessages = null,
    flagsCheckedAt = null, syncedAt = null,
)

fun mail(accountId: String, folderId: Long, remoteId: String?) = MailEntity(
    accountId = accountId, folderId = folderId, remoteId = remoteId, messageId = null, gmailId = null,
    subject = "s", fromName = "f", fromAddress = "f@example.test", recipients = "", receivedAt = 1,
    preview = "", read = false, starred = false, attachments = emptyList(),
)
