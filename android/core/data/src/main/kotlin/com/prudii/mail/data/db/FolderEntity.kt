package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class FolderRole { INBOX, SENT, DRAFTS, ARCHIVE, SPAM, TRASH, ALL, STARRED, IMPORTANT, CUSTOM }

@Entity(
    tableName = "folders",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["accountId", "path"], unique = true)],
)
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val path: String,
    val name: String,
    val role: FolderRole,
    val selectable: Boolean,
    val uidValidity: Long?,
    val syncedUpTo: Long?,
    /** Everything from here up is loaded; 0: the window is complete. */
    val backfillTo: Long?,
    val serverUidNext: Long?,
    val serverMessages: Int?,
    val flagsCheckedAt: Long?,
    val syncedAt: Long?,
    /** Outlook: the delta link (or next link) of the folder. */
    val syncLink: String? = null,
    /** Outlook: a new full round began at this time (after a lost link). */
    val reloadSince: Long? = null,
    /** Outlook: "load older" asks below this time. Only the first round and "load older" lower it, never a moved-in mail. */
    val olderBound: Long? = null,
) {
    override fun toString() = "FolderEntity(redacted)"
}
