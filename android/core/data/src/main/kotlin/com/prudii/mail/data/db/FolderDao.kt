package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.prudii.mail.data.FolderRow
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT COUNT(*) FROM accounts WHERE id = :accountId")
    suspend fun accountCount(accountId: String): Int

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun folder(id: Long): FolderEntity?

    @Query("SELECT * FROM folders WHERE accountId = :accountId")
    suspend fun folders(accountId: String): List<FolderEntity>

    @Insert suspend fun insert(folder: FolderEntity): Long

    @Query("UPDATE folders SET name = :name, role = :role, selectable = :selectable WHERE id = :id")
    suspend fun updateDescription(id: Long, name: String, role: FolderRole, selectable: Boolean)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "UPDATE folders SET uidValidity = :uidValidity, syncedUpTo = :syncedUpTo, backfillTo = :backfillTo, serverUidNext = :serverUidNext, " +
            "serverMessages = :serverMessages, flagsCheckedAt = :flagsCheckedAt, syncedAt = :syncedAt WHERE id = :id",
    )
    suspend fun updateCursors(
        id: Long, uidValidity: Long?, syncedUpTo: Long?, backfillTo: Long?, serverUidNext: Long?,
        serverMessages: Int?, flagsCheckedAt: Long?, syncedAt: Long?,
    )

    @Query(
        "SELECT f.id AS id, f.accountId AS accountId, f.name AS name, f.role AS role, " +
            "(SELECT COUNT(*) FROM mails m WHERE m.folderId = f.id AND " + VISIBLE_M + " AND " + READ_M + " = 0) AS unread, " +
            "f.syncedAt AS syncedAt, (f.syncedUpTo IS NULL) AS loading " +
            "FROM folders f WHERE f.selectable = 1 ORDER BY f.accountId, f.id",
    )
    fun rows(): Flow<List<FolderRow>>
}
