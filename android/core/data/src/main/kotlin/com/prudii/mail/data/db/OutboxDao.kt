package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
    @Insert suspend fun insert(row: OutboxEntity): Long

    @Query("SELECT * FROM outbox WHERE id = :id")
    suspend fun byId(id: Long): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE accountId = :accountId ORDER BY queuedAt, id")
    suspend fun ofAccount(accountId: String): List<OutboxEntity>

    @Insert suspend fun insertCleanup(row: OutboxCleanupEntity)

    @Query("SELECT * FROM outbox_cleanup WHERE accountId = :accountId")
    suspend fun cleanups(accountId: String): List<OutboxCleanupEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertCleanupOnce(row: OutboxCleanupEntity)

    @Query("SELECT * FROM outbox WHERE draftId = :draftId")
    suspend fun byDraft(draftId: Long): OutboxEntity?

    @Query("SELECT * FROM outbox ORDER BY queuedAt, id")
    fun watchAll(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM drafts WHERE id IN (SELECT draftId FROM outbox)")
    fun watchQueuedDrafts(): Flow<List<DraftEntity>>

    @Query("SELECT * FROM outbox")
    suspend fun all(): List<OutboxEntity>

    @Query("SELECT source FROM outbox")
    suspend fun sources(): List<String>

    @Query("SELECT COUNT(*) FROM outbox WHERE state = 'SENDING'")
    suspend fun sendingCount(): Int

    /** The oldest due mail of the account. Due: [now] reached, or [now] + [maxWait] passed (the clock was set back). */
    @Query(
        "SELECT id FROM outbox WHERE accountId = :accountId AND state = 'QUEUED' AND (notBefore <= :now OR notBefore > :now + :maxWait) " +
            "ORDER BY queuedAt, id LIMIT 1",
    )
    suspend fun nextDue(accountId: String, now: Long, maxWait: Long): Long?

    /** The claim: one statement, only while the row is still QUEUED and due. */
    @Query(
        "UPDATE outbox SET state = 'SENDING', owner = :owner, changedAt = :now WHERE id = :id AND state = 'QUEUED' " +
            "AND (notBefore <= :now OR notBefore > :now + :maxWait)",
    )
    suspend fun claim(id: Long, owner: String, now: Long, maxWait: Long): Int

    @Query("DELETE FROM outbox WHERE id = :id AND ((state = 'QUEUED' AND handedOver = 0) OR state = 'FAILED')")
    suspend fun deleteForUndo(id: Long): Int

    @Query("DELETE FROM outbox WHERE id = :id AND state IN ('QUEUED', 'FAILED', 'UNCERTAIN')")
    suspend fun deleteForDiscard(id: Long): Int

    @Query("DELETE FROM outbox WHERE id = :id AND state = 'SENT'")
    suspend fun deleteSent(id: Long): Int

    @Query("UPDATE outbox SET remoteId = :remoteId, remoteReady = :ready, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun setRemote(id: Long, owner: String, remoteId: String?, ready: Boolean, now: Long): Int

    @Query("UPDATE outbox SET handedOver = 1, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun handOver(id: Long, owner: String, now: Long): Int

    @Query("UPDATE outbox SET state = 'SENT', owner = NULL, filed = :filed, attempts = 0, checks = 0, reason = NULL, notBefore = :now, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun sent(id: Long, owner: String, filed: Boolean, now: Long): Int

    @Query("UPDATE outbox SET state = 'SENT', owner = NULL, filed = :filed, attempts = 0, checks = 0, reason = NULL, notBefore = :now, changedAt = :now WHERE id = :id AND state = 'UNCERTAIN'")
    suspend fun sentFromUncertain(id: Long, filed: Boolean, now: Long): Int

    @Query("UPDATE outbox SET state = 'UNCERTAIN', owner = NULL, checks = :checks, reason = NULL, notBefore = :now, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun unclear(id: Long, owner: String, checks: Int, now: Long): Int

    /** The user is asked at once: only raises checks, keeps handedOver and the time of the doubt. */
    @Query("UPDATE outbox SET checks = :checks, reason = NULL WHERE id = :id AND state = 'UNCERTAIN'")
    suspend fun unclearAgain(id: Long, checks: Int): Int

    /** A claim that was never handed to the caller goes back as it was; handedOver stays. */
    @Query("UPDATE outbox SET state = 'QUEUED', owner = NULL, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun release(id: Long, owner: String, now: Long): Int

    @Query(
        "UPDATE outbox SET state = 'QUEUED', owner = NULL, handedOver = 0, notBefore = :notBefore, reason = :reason, attempts = attempts + :attempt, changedAt = :now " +
            "WHERE id = :id AND state = 'SENDING' AND owner = :owner",
    )
    suspend fun later(id: Long, owner: String, notBefore: Long, reason: OutboxReason?, attempt: Int, now: Long): Int

    @Query("UPDATE outbox SET state = 'FAILED', owner = NULL, reason = :reason, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun failed(id: Long, owner: String, reason: OutboxReason, now: Long): Int

    @Query("UPDATE outbox SET state = 'FAILED', reason = 'LOGIN', changedAt = :now WHERE accountId = :accountId AND state = 'QUEUED' AND handedOver = 0")
    suspend fun refuseQueued(accountId: String, now: Long): Int

    @Query("UPDATE outbox SET state = 'FAILED', owner = NULL, reason = 'LOGIN', changedAt = :now WHERE accountId = :accountId AND state = 'SENDING' AND owner = :owner AND handedOver = 0")
    suspend fun refuseOwn(accountId: String, owner: String, now: Long): Int

    /** Waiting or held mails the server may already have: the user decides. */
    @Query(
        "UPDATE outbox SET state = 'UNCERTAIN', owner = NULL, checks = :checks, notBefore = :now, changedAt = :now WHERE accountId = :accountId " +
            "AND handedOver = 1 AND (state = 'QUEUED' OR (state = 'SENDING' AND owner = :owner))",
    )
    suspend fun refuseHandedOver(accountId: String, owner: String, checks: Int, now: Long): Int

    @Query("UPDATE outbox SET state = 'QUEUED', reason = NULL, attempts = 0, notBefore = :now, changedAt = :now WHERE accountId = :accountId AND state = 'FAILED' AND reason = 'LOGIN' AND handedOver = 0")
    suspend fun loginBack(accountId: String, now: Long): Int

    @Query("UPDATE outbox SET state = 'QUEUED', owner = NULL, attempts = 0, checks = 0, reason = NULL, notBefore = :now, changedAt = :now WHERE id = :id AND state IN ('UNCERTAIN', 'FAILED')")
    suspend fun resend(id: Long, now: Long): Int

    @Query("UPDATE outbox SET handedOver = 0, changedAt = :now WHERE id = :id AND state = 'SENDING' AND owner = :owner")
    suspend fun clearHandOver(id: Long, owner: String, now: Long): Int

    @Query("UPDATE outbox SET state = 'SENT', owner = NULL, filed = 0, attempts = 0, reason = NULL, notBefore = :now, changedAt = :now WHERE id = :id AND state = 'UNCERTAIN'")
    suspend fun arrived(id: Long, now: Long): Int

    @Query("UPDATE outbox SET notBefore = :notBefore, checks = MIN(checks + :count, :max) WHERE id = :id AND state = 'UNCERTAIN'")
    suspend fun checked(id: Long, notBefore: Long, count: Int, max: Int): Int

    @Query("UPDATE outbox SET notBefore = :notBefore, attempts = attempts + 1 WHERE id = :id AND state = 'SENT'")
    suspend fun copyLater(id: Long, notBefore: Long): Int

    @Query("UPDATE outbox SET reason = 'COPY', changedAt = :now WHERE id = :id AND state = 'SENT'")
    suspend fun copyFailed(id: Long, now: Long): Int

    @Query("UPDATE outbox SET reason = NULL, attempts = 0, notBefore = :now, changedAt = :now WHERE id = :id AND state = 'SENT' AND reason = 'COPY'")
    suspend fun retryCopy(id: Long, now: Long): Int

    @Query("UPDATE outbox SET state = 'UNCERTAIN', owner = NULL, checks = 0, notBefore = :now, changedAt = :now WHERE state = 'SENDING' AND handedOver = 1 AND (owner IS NULL OR owner != :owner)")
    suspend fun recoverHandedOver(owner: String, now: Long): Int

    @Query("UPDATE outbox SET state = 'QUEUED', owner = NULL, changedAt = :now WHERE state = 'SENDING' AND handedOver = 0 AND (owner IS NULL OR owner != :owner)")
    suspend fun recoverNotHandedOver(owner: String, now: Long): Int

    /** UNCERTAIN rows still to look at: not asked yet, due. */
    @Query(
        "SELECT * FROM outbox WHERE accountId = :accountId AND state = 'UNCERTAIN' AND checks < :maxChecks AND changedAt > :askedBefore " +
            "AND (checks > 0 OR changedAt + :first <= :now) " +
            "AND (notBefore <= :now OR notBefore > :now + :maxWait) ORDER BY queuedAt, id",
    )
    suspend fun dueChecks(accountId: String, now: Long, maxWait: Long, maxChecks: Int, askedBefore: Long, first: Long): List<OutboxEntity>

    /** SENT rows whose copy is still to be filed (not given up). */
    @Query(
        "SELECT * FROM outbox WHERE accountId = :accountId AND state = 'SENT' AND reason IS NULL " +
            "AND (notBefore <= :now OR notBefore > :now + :maxWait) ORDER BY queuedAt, id",
    )
    suspend fun dueCopies(accountId: String, now: Long, maxWait: Long): List<OutboxEntity>

    @Query("SELECT DISTINCT accountId FROM outbox WHERE state IN ('QUEUED', 'UNCERTAIN', 'SENT') UNION SELECT accountId FROM outbox_cleanup")
    suspend fun accountsWithWork(): List<String>

    @Query("SELECT * FROM outbox_cleanup")
    suspend fun allCleanups(): List<OutboxCleanupEntity>

    @Query("DELETE FROM outbox_cleanup WHERE accountId = :accountId AND remoteId = :remoteId")
    suspend fun deleteCleanup(accountId: String, remoteId: String): Int
}
