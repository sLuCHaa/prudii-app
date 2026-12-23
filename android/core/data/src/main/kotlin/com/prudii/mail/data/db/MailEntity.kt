package com.prudii.mail.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

data class AttachmentInfo(val name: String, val bytes: Long)

@Entity(
    tableName = "mails",
    foreignKeys = [ForeignKey(FolderEntity::class, ["id"], ["folderId"], onDelete = ForeignKey.CASCADE)],
    indices = [
        Index(value = ["folderId", "remoteId"], unique = true),
        Index(value = ["folderId", "receivedAt"]),
        Index(value = ["accountId", "messageId"]),
        Index(value = ["accountId", "remoteId"]),
    ],
)
data class MailEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val folderId: Long,
    /** Null while the folder is reloaded. */
    val remoteId: String?,
    val messageId: String?,
    val gmailId: String?,
    val subject: String,
    val fromName: String,
    val fromAddress: String,
    val recipients: String,
    val receivedAt: Long,
    val preview: String,
    val read: Boolean,
    val starred: Boolean,
    val attachments: List<AttachmentInfo>,
    /** Outlook: the time of the last round that saw this mail. */
    val seenAt: Long? = null,
    /** Outlook inbox: created by a round and not yet handed to the caller as new. Survives aborted runs. */
    @ColumnInfo(defaultValue = "0") val unannounced: Boolean = false,
)
