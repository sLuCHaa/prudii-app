package com.prudii.mail.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.prudii.mail.rules.Recipient

enum class DraftKind { NEW, REPLY, REPLY_ALL, FORWARD }

/** A mail being written. [originalId] has no foreign key: the original may go while the draft stays. */
@Entity(
    tableName = "drafts",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["accountId"])],
)
data class DraftEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val kind: DraftKind,
    val originalId: Long?,
    val inReplyTo: String?,
    val references: List<String>,
    @ColumnInfo(name = "to") val to: List<Recipient>,
    val cc: List<Recipient>,
    val bcc: List<Recipient>,
    val subject: String,
    val text: String,
    val quoteText: String?,
    val quoteHtml: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    override fun toString() = "DraftEntity(redacted)"
}

enum class FileState { LOADING, READY, FAILED }

/** An attachment of a draft. Files live below filesDir/drafts/<draftId>/. */
@Entity(
    tableName = "draft_files",
    foreignKeys = [ForeignKey(DraftEntity::class, ["id"], ["draftId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["draftId"])],
)
data class DraftFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val draftId: Long,
    val name: String,
    val mime: String,
    val bytes: Long,
    val file: String?,
    val originalFile: String?,
    val originalBytes: Long?,
    val useOriginal: Boolean,
    val locationRemoved: Boolean,
    val contentId: String?,
    val state: FileState,
    /** Still to be loaded from the original mail. */
    val source: AttachmentInfo?,
) {
    override fun toString() = "DraftFileEntity(redacted)"
}
