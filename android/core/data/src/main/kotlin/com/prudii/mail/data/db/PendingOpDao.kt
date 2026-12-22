package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Query
import com.prudii.mail.data.FailedOp
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingOpDao {
    @Query("SELECT COUNT(*) FROM pending_ops WHERE mailId = :mailId")
    suspend fun countForMail(mailId: Long): Int

    /** Actions that wait in the folder or aim at it. */
    @Query("SELECT COUNT(*) FROM pending_ops WHERE targetFolderId = :folderId OR mailId IN (SELECT id FROM mails WHERE folderId = :folderId)")
    suspend fun countForFolder(folderId: Long): Int

    @Query("UPDATE pending_ops SET state = :state, reason = :reason WHERE mailId = :mailId")
    suspend fun markMail(mailId: Long, state: OpState, reason: OpReason)

    @Query("DELETE FROM pending_ops WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "SELECT o.id AS id, o.type AS type, COALESCE(o.reason, 'REFUSED') AS reason, COALESCE(m.subject, '') AS subject, a.name AS accountName " +
            "FROM pending_ops o JOIN accounts a ON a.id = o.accountId LEFT JOIN mails m ON m.id = o.mailId " +
            "WHERE o.state = 'FAILED' ORDER BY o.createdAt, o.id",
    )
    fun failed(): Flow<List<FailedOp>>
}
