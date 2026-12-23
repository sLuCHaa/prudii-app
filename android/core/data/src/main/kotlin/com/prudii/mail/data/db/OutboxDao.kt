package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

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
}
