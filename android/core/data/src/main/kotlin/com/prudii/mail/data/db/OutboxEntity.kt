package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class OutboxState { QUEUED, SENDING, SENT, UNCERTAIN, FAILED }
enum class OutboxReason { LOGIN, NO_SERVER, RECIPIENT, TOO_LARGE, REJECTED, TOO_SLOW, NO_ANSWER, COPY }

/**
 * A mail to send. The draft link is NO_ACTION on purpose: a draft with a row here cannot be deleted; deleting the
 * account removes both in one statement.
 */
@Entity(
    tableName = "outbox",
    foreignKeys = [
        ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DraftEntity::class, ["id"], ["draftId"], onDelete = ForeignKey.NO_ACTION),
    ],
    indices = [
        Index(value = ["draftId"], unique = true),
        Index(value = ["messageId"], unique = true),
        Index(value = ["accountId", "state"]),
    ],
)
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val draftId: Long,
    val messageId: String,
    /** Name below filesDir/outbox/. */
    val source: String,
    val state: OutboxState,
    val owner: String?,
    val handedOver: Boolean,
    val attempts: Int,
    val checks: Int,
    val notBefore: Long,
    val reason: OutboxReason?,
    /** Outlook draft. */
    val remoteId: String?,
    val remoteReady: Boolean,
    val filed: Boolean,
    val queuedAt: Long,
    val changedAt: Long,
) {
    override fun toString() = "OutboxEntity(redacted)"
}

/** Outlook drafts that are no longer needed. */
@Entity(
    tableName = "outbox_cleanup",
    primaryKeys = ["accountId", "remoteId"],
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE)],
)
data class OutboxCleanupEntity(val accountId: String, val remoteId: String) {
    override fun toString() = "OutboxCleanupEntity(redacted)"
}
