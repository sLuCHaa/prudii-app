package com.prudii.mail.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef

fun openOpDb(): AppDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()

suspend fun AppDatabase.account(id: String, kind: AccountKind = AccountKind.IMAP) {
    accountDao().insertAccount(AccountEntity(id, kind, id, 0, 0))
}

suspend fun AppDatabase.folder(accountId: String, path: String, role: FolderRole): Long =
    accountDao().insertFolder(
        FolderEntity(
            accountId = accountId, path = path, name = path, role = role, selectable = true, uidValidity = null, syncedUpTo = null,
            backfillTo = null, serverUidNext = null, serverMessages = null, flagsCheckedAt = null, syncedAt = null,
        ),
    )

suspend fun AppDatabase.mail(accountId: String, folderId: Long, uid: String?, read: Boolean = false, starred: Boolean = false, messageId: String? = "m$uid"): Long =
    accountDao().insertMail(
        MailEntity(
            accountId = accountId, folderId = folderId, remoteId = uid, messageId = messageId, gmailId = null, subject = "s", fromName = "f",
            fromAddress = "f@example.test", recipients = "", receivedAt = 1, preview = "", read = read, starred = starred, attachments = emptyList(),
        ),
    )

class Call(val kind: String, val ref: RemoteMailRef, val value: Boolean? = null, val target: String? = null)

class FakeActions(var script: suspend (Call) -> ActionResult = { ActionResult.Done }) : RemoteActions {
    val calls = mutableListOf<Call>()
    private suspend fun go(call: Call): ActionResult { calls += call; return script(call) }
    override suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean) = go(Call("read", mail, value = read))
    override suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean) = go(Call("star", mail, value = starred))
    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String) = go(Call("move", mail, target = targetPath))
    override suspend fun delete(accountId: String, mail: RemoteMailRef) = go(Call("delete", mail))
    override suspend fun emptyTrash(accountId: String, folderPath: String) = go(Call("empty", RemoteMailRef(folderPath, "", null, 0)))
}

class RecordedEvents : SyncEvents {
    val words = mutableListOf<String>()
    override fun record(kind: AccountKind, event: String) { words += event }
}
