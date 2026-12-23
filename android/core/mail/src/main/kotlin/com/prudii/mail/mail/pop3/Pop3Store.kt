package com.prudii.mail.mail.pop3

import androidx.room.withTransaction
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State

private val LOCAL_FOLDERS = listOf(
    RemoteFolder("INBOX", "Inbox", FolderRole.INBOX, true),
    RemoteFolder("ARCHIVE", "Archive", FolderRole.ARCHIVE, true),
    RemoteFolder("TRASH", "Trash", FolderRole.TRASH, true),
    RemoteFolder("SENT", "Sent", FolderRole.SENT, true),
)

/** Source files of copies of sent mails start with this; no server knows them, so the fetch leaves them alone. */
internal const val SENT_SOURCE_PREFIX = "sent-"

internal fun Pop3MailEntity.isSentCopy() = source?.startsWith(SENT_SOURCE_PREFIX) == true

/** The database side of a POP3 account: four folders that only exist on the device. */
class Pop3Store(
    private val db: AppDatabase,
    private val store: MailStore,
    val files: Pop3Files,
    private val clock: () -> Long,
) {
    /** Creates inbox, archive, trash and sent once; an account from before gets the last one now. */
    suspend fun folders(accountId: String): Map<FolderRole, FolderEntity> {
        val wanted = LOCAL_FOLDERS.map { it.role }
        val known = db.folderDao().folders(accountId).filter { it.role in wanted }
        if (known.map { it.role }.toSet().size == wanted.size) return known.associateBy { it.role }
        store.putFolders(accountId, LOCAL_FOLDERS)
        return db.folderDao().folders(accountId).filter { it.role in wanted }.associateBy { it.role }
    }

    /** The mail row and the state of [item] change together, or not at all. Returns the id of the mail row. */
    suspend fun save(
        item: Pop3MailEntity, file: StoredFile, mail: NewMail, state: Pop3State = Pop3State.STORED,
        announce: Boolean = false,
    ): Long = db.withTransaction {
        val inbox = folders(item.accountId).getValue(FolderRole.INBOX)
        // The mark is set by the write that creates the row, so a run that ends later still finds the count.
        val created = store.putPage(inbox, listOf(mail), announce)
        val mailId = created.firstOrNull() ?: checkNotNull(db.mailDao().byRemote(inbox.id, mail.remoteId)).id
        val dao = db.pop3MailDao()
        // A row of the same UIDL is the one that waited for this fetch.
        val id = item.id.takeIf { it != 0L } ?: item.uidl?.let { dao.byUidl(item.accountId, it)?.id } ?: 0L
        val stored = item.copy(
            id = id, mailId = mailId, messageId = mail.messageId, date = mail.receivedAt, source = file.name,
            sha256 = file.sha256, state = state, fetchedAt = clock(),
        )
        if (id == 0L) dao.insert(stored) else dao.update(stored)
        mailId
    }

    /**
     * The copy of a sent mail: a read mail in the Sent folder, and a row without UIDL that only keeps the source file
     * known. Returns the id of the mail row.
     */
    suspend fun saveSent(accountId: String, file: StoredFile, mail: NewMail): Long = db.withTransaction {
        val sent = folders(accountId).getValue(FolderRole.SENT)
        val created = store.putPage(sent, listOf(mail), announce = false)
        val mailId = created.firstOrNull() ?: checkNotNull(db.mailDao().byRemote(sent.id, mail.remoteId)).id
        db.pop3MailDao().insert(
            Pop3MailEntity(
                accountId = accountId, uidl = null, mailId = mailId, messageId = mail.messageId, date = mail.receivedAt,
                source = file.name, sha256 = file.sha256, state = Pop3State.STORED, quiet = true, matched = false,
                fetchedAt = clock(),
            ),
        )
        mailId
    }

    suspend fun hasSource(accountId: String, name: String): Boolean = db.pop3MailDao().bySource(accountId, name) != null

    /** How many unread mails of the inbox wait to be announced. They stay marked until [MailStore.announced]. */
    suspend fun unannouncedCount(accountId: String): Int = store.unannounced(accountId).size

    /** Server or user changed: mails stay, UIDLs are forgotten. */
    suspend fun forgetServer(accountId: String) {
        db.withTransaction {
            db.pop3MailDao().forgetUidls(accountId)
            db.pop3MailDao().deleteUnfetched(accountId)
        }
    }
}
