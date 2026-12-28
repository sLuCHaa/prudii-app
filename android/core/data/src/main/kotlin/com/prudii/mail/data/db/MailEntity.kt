package com.prudii.mail.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

data class AttachmentInfo(
    val name: String, val bytes: Long,
    /** IMAP: section. Outlook: attachment id. POP3: index of the leaf part. Null: stored before schema 4. */
    val part: String? = null,
    val mime: String = "application/octet-stream",
    val contentId: String? = null,
    /** IMAP transfer encoding; the other kinds deliver decoded bytes. */
    val encoding: String? = null,
    /** Content-Location of the part: the address the HTML may use for this picture. */
    val location: String? = null,
)

@Entity(
    tableName = "mails",
    foreignKeys = [ForeignKey(FolderEntity::class, ["id"], ["folderId"], onDelete = ForeignKey.CASCADE)],
    indices = [
        Index(value = ["folderId", "remoteId"], unique = true),
        Index(value = ["folderId", "receivedAt"]),
        Index(value = ["receivedAt", "id"]),
        Index(value = ["accountId", "messageId"]),
        Index(value = ["accountId", "remoteId"]),
        Index(value = ["accountId", "threadKey"]),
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
    /** The conversation within the account; see [threadKey]. */
    val threadKey: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val replyTo: List<String> = emptyList(),
    @ColumnInfo(defaultValue = "'{}'") val headers: Map<String, String> = emptyMap(),
    /** Pictures the HTML shows by cid:. Never part of [attachments]. */
    @ColumnInfo(defaultValue = "'[]'") val inlineParts: List<AttachmentInfo> = emptyList(),
    /** False for rows from before schema 4: their threads, headers and parts are fetched when the mail is opened. */
    @ColumnInfo(defaultValue = "0") val complete: Boolean = true,
    /** Null = not checked, else none, caution, warning. */
    val scamLevel: String? = null,
    /** JSON array. */
    @ColumnInfo(defaultValue = "'[]'") val scamReasons: String = "[]",
    val inReplyTo: String? = null,
    @ColumnInfo(name = "references", defaultValue = "'[]'") val references: List<String> = emptyList(),
)
