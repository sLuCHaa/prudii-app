package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.prudii.mail.data.FailedOp
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingOpDao {
    @Query("SELECT COUNT(*) FROM pending_ops WHERE mailId = :mailId")
    suspend fun countForMail(mailId: Long): Int

    /** Actions that wait in the folder or aim at it. */
    @Query("SELECT COUNT(*) FROM pending_ops WHERE targetFolderId = :folderId OR mailId IN (SELECT id FROM mails WHERE folderId = :folderId)")
    suspend fun countForFolder(folderId: Long): Int

    /** Waiting moves of mails that lie in the folder; they go before the folder is emptied. */
    @Query("SELECT COUNT(*) FROM pending_ops WHERE type = 'MOVE' AND state = 'WAITING' AND mailId IN (SELECT id FROM mails WHERE folderId = :folderId)")
    suspend fun waitingMovesFrom(folderId: Long): Int

    /** The actions of the mails of a folder whose mails the server has deleted; they have nothing left to do. */
    @Query("DELETE FROM pending_ops WHERE type <> 'EMPTY_TRASH' AND mailId IN (SELECT id FROM mails WHERE folderId = :folderId)")
    suspend fun deleteForFolder(folderId: Long)

    @Query("SELECT * FROM pending_ops WHERE mailId = :mailId")
    suspend fun forMail(mailId: Long): List<PendingOpEntity>

    /** An action that already failed keeps its own reason. */
    @Query("UPDATE pending_ops SET state = 'FAILED', reason = :reason WHERE id = :id AND state = 'WAITING'")
    suspend fun fail(id: Long, reason: OpReason): Int

    /** Gives the actions of one mail to another; those whose type the other already has stay behind. */
    @Query("UPDATE OR IGNORE pending_ops SET mailId = :to WHERE mailId = :from")
    suspend fun moveOps(from: Long, to: Long): Int

    /** Waiting actions of one mail; its row is going away. */
    @Query("UPDATE pending_ops SET state = 'FAILED', reason = :reason WHERE mailId = :mailId AND state = 'WAITING'")
    suspend fun failWaitingForMail(mailId: Long, reason: OpReason): Int

    /** Every waiting action of the account; their mails are going away. */
    @Query("UPDATE pending_ops SET state = 'FAILED', reason = :reason WHERE accountId = :accountId AND state = 'WAITING'")
    suspend fun failWaiting(accountId: String, reason: OpReason): Int

    @Query("SELECT * FROM pending_ops WHERE id = :id")
    suspend fun byId(id: Long): PendingOpEntity?

    @Query("SELECT * FROM pending_ops WHERE mailId = :mailId AND type = :type")
    suspend fun byMailAndType(mailId: Long, type: OpType): PendingOpEntity?

    /** Waiting actions of the account whose time has come. */
    @Query("SELECT * FROM pending_ops WHERE accountId = :accountId AND state = 'WAITING' AND notBefore <= :now")
    suspend fun due(accountId: String, now: Long): List<PendingOpEntity>

    @Query("SELECT COUNT(*) FROM pending_ops WHERE accountId = :accountId AND state = 'WAITING'")
    suspend fun waitingCount(accountId: String): Int

    @Insert suspend fun insert(op: PendingOpEntity): Long

    @Update suspend fun update(op: PendingOpEntity)

    /** Written before the request: its answer may get lost. */
    @Query("UPDATE pending_ops SET started = 1 WHERE id = :id AND revision = :revision AND state = 'WAITING'")
    suspend fun markStarted(id: Long, revision: Int): Int

    /** Only a refusal of the revision that was sent counts. */
    @Query("UPDATE pending_ops SET attempts = attempts + 1 WHERE id = :id AND revision = :revision AND state = 'WAITING'")
    suspend fun countRefusal(id: Long, revision: Int): Int

    /** Takes back an action that has not been sent yet. */
    @Query("DELETE FROM pending_ops WHERE id = :id AND started = 0")
    suspend fun deleteUnsent(id: Long): Int

    @Query("UPDATE pending_ops SET state = 'WAITING', attempts = 0, reason = NULL, notBefore = 0 WHERE id = :id")
    suspend fun reset(id: Long)

    @Query("DELETE FROM pending_ops WHERE mailId = :mailId")
    suspend fun deleteForMail(mailId: Long)

    @Query("DELETE FROM pending_ops WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "SELECT o.id AS id, o.type AS type, COALESCE(o.reason, 'REFUSED') AS reason, COALESCE(m.subject, '') AS subject, " +
            "a.id AS accountId, a.name AS accountName, o.value AS value, " +
            "CASE o.type WHEN 'READ' THEN m.read WHEN 'STAR' THEN m.starred END AS serverValue, " +
            "s.role AS sourceRole, s.name AS sourceName, t.role AS targetRole, t.name AS targetName " +
            "FROM pending_ops o JOIN accounts a ON a.id = o.accountId LEFT JOIN mails m ON m.id = o.mailId " +
            "LEFT JOIN folders s ON s.id = CASE o.type WHEN 'EMPTY_TRASH' THEN o.targetFolderId ELSE m.folderId END LEFT JOIN folders t ON t.id = o.targetFolderId " +
            "WHERE o.state = 'FAILED' ORDER BY o.createdAt, o.id",
    )
    fun failed(): Flow<List<FailedOp>>
}
