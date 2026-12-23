package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DraftDao {
    @Insert suspend fun insert(draft: DraftEntity): Long

    @Query("SELECT * FROM drafts WHERE id = :id")
    suspend fun byId(id: Long): DraftEntity?

    @Query("SELECT * FROM drafts WHERE accountId = :accountId ORDER BY updatedAt DESC, id DESC")
    suspend fun ofAccount(accountId: String): List<DraftEntity>

    /** Fails while the draft has a row in the outbox. */
    @Query("DELETE FROM drafts WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert suspend fun insertFile(file: DraftFileEntity): Long

    @Query("SELECT * FROM draft_files WHERE draftId = :draftId ORDER BY id")
    suspend fun files(draftId: Long): List<DraftFileEntity>

    @Update suspend fun update(draft: DraftEntity)

    @Query("SELECT * FROM drafts WHERE id = :id")
    fun watch(id: Long): Flow<DraftEntity?>

    @Query("SELECT * FROM draft_files WHERE draftId = :draftId ORDER BY id")
    fun watchFiles(draftId: Long): Flow<List<DraftFileEntity>>

    /** Drafts without a row in the outbox, newest first. */
    @Query("SELECT * FROM drafts WHERE id NOT IN (SELECT draftId FROM outbox) ORDER BY updatedAt DESC, id DESC")
    fun watchOpen(): Flow<List<DraftEntity>>

    @Query("SELECT * FROM draft_files WHERE draftId NOT IN (SELECT draftId FROM outbox) ORDER BY id")
    fun watchOpenFiles(): Flow<List<DraftFileEntity>>

    @Query("SELECT COUNT(*) FROM outbox WHERE draftId = :draftId")
    suspend fun outboxRows(draftId: Long): Int

    @Query("SELECT * FROM draft_files WHERE state = :state")
    suspend fun filesIn(state: FileState): List<DraftFileEntity>

    @Query("SELECT * FROM draft_files WHERE id = :id")
    suspend fun file(id: Long): DraftFileEntity?

    @Update suspend fun updateFile(file: DraftFileEntity)

    @Query("DELETE FROM draft_files WHERE id = :id")
    suspend fun deleteFile(id: Long)

    /** What goes out: the original where it is chosen, else the file. [exceptId] leaves one file out. */
    @Query(
        "SELECT COALESCE(SUM(CASE WHEN useOriginal = 1 AND originalBytes IS NOT NULL THEN originalBytes ELSE bytes END), 0) " +
            "FROM draft_files WHERE draftId = :draftId AND id != :exceptId",
    )
    suspend fun outgoingBytes(draftId: Long, exceptId: Long = 0): Long

    @Query("SELECT file FROM draft_files WHERE draftId = :draftId AND file IS NOT NULL UNION SELECT originalFile FROM draft_files WHERE draftId = :draftId AND originalFile IS NOT NULL")
    suspend fun fileNames(draftId: Long): List<String>
}
