package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** [EMPTY_TRASH]: one per trash folder, not per mail: its [PendingOpEntity.targetFolderId] is the folder and its mailId the negative folder id. */
enum class OpType { READ, STAR, MOVE, DELETE, EMPTY_TRASH }
enum class OpState { WAITING, FAILED }
enum class OpReason { REFUSED, NOT_FOUND }

/** No cascade from the mail: a waiting action is never dropped silently. */
@Entity(
    tableName = "pending_ops",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [
        Index(value = ["mailId", "type"], unique = true),
        Index(value = ["accountId", "state"]),
    ],
)
data class PendingOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val mailId: Long,
    val type: OpType,
    val value: Boolean?,
    val targetFolderId: Long?,
    val revision: Int,
    /** A try has begun; its answer may be lost. */
    val started: Boolean,
    /** Refusals only. */
    val attempts: Int,
    val state: OpState,
    val reason: OpReason?,
    val notBefore: Long,
    val createdAt: Long,
)
