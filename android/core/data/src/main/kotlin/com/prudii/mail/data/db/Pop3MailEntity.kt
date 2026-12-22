package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class Pop3State { OPEN, OLDER, STORED, DELETED, TOO_LARGE }

/**
 * One mail of a POP3 mailbox. DELETED stays as a marker so the mail never comes back.
 * No foreign key on [mailId]: the marker outlives the mail row.
 */
@Entity(
    tableName = "pop3_mails",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [
        Index(value = ["accountId", "uidl"], unique = true),
        Index(value = ["mailId"]),
    ],
)
data class Pop3MailEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val uidl: String?,
    val mailId: Long?,
    val messageId: String?,
    val date: Long?,
    val source: String?,
    val sha256: String?,
    val state: Pop3State,
    /** From the first fetch or "load older": no notification. */
    val quiet: Boolean,
    /** Assigned again after new UIDLs: compare before DELE. */
    val matched: Boolean,
    val fetchedAt: Long?,
) {
    override fun toString() = "Pop3MailEntity(redacted)"
}
