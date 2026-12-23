package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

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
}
