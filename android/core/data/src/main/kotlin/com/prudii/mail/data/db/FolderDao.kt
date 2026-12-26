package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.prudii.mail.data.FolderRow
import kotlinx.coroutines.flow.Flow

/**
 * Gmail copies (All Mail, Starred, Important) only count what has no other place in the account;
 * a mail that is in the inbox counts there.
 */
private const val COUNTED_ONCE =
    "(f.role NOT IN ('ALL', 'STARRED', 'IMPORTANT') OR m.gmailId IS NULL OR NOT EXISTS (SELECT 1 FROM mails x JOIN folders fx ON fx.id = x.folderId " +
        "WHERE x.accountId = m.accountId AND x.gmailId = m.gmailId AND fx.role NOT IN ('ALL', 'STARRED', 'IMPORTANT') AND " + VISIBLE_X + "))"

/** One selectable folder as the first fetch looks at it; [done] once its window is loaded. */
data class FirstFetchFolder(val id: Long, val accountId: String, val name: String, val role: FolderRole, val done: Boolean, val syncedAt: Long?)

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

    /** Like [updateCursors], and the CONDSTORE state with it. */
    @Query(
        "UPDATE folders SET uidValidity = :uidValidity, syncedUpTo = :syncedUpTo, backfillTo = :backfillTo, serverUidNext = :serverUidNext, " +
            "serverMessages = :serverMessages, flagsCheckedAt = :flagsCheckedAt, syncedAt = :syncedAt, " +
            "highestModSeq = :highestModSeq, flagsFullAt = :flagsFullAt WHERE id = :id",
    )
    suspend fun updateCursorsWithModSeq(
        id: Long, uidValidity: Long?, syncedUpTo: Long?, backfillTo: Long?, serverUidNext: Long?,
        serverMessages: Int?, flagsCheckedAt: Long?, syncedAt: Long?, highestModSeq: Long?, flagsFullAt: Long?,
    )

    /** Forget the change number: the next run compares all marks of the folder. */
    @Query("UPDATE folders SET highestModSeq = NULL, flagsFullAt = NULL WHERE id = :id")
    suspend fun forgetModSeq(id: Long)

    @Query("UPDATE folders SET syncLink = :syncLink, syncedUpTo = :syncedUpTo, backfillTo = :backfillTo WHERE id = :id")
    suspend fun updateLinkCursors(id: Long, syncLink: String?, syncedUpTo: Long?, backfillTo: Long?)

    /** Only ever lowers the bound. */
    @Query("UPDATE folders SET olderBound = :bound WHERE id = :id AND (olderBound IS NULL OR olderBound > :bound)")
    suspend fun lowerOlderBound(id: Long, bound: Long)

    @Query("UPDATE folders SET reloadSince = :reloadSince WHERE id = :id")
    suspend fun updateReload(id: Long, reloadSince: Long?)

    @Query(
        "SELECT f.id AS id, f.accountId AS accountId, f.name AS name, f.role AS role, f.path AS path, " +
            "(SELECT COUNT(*) FROM mails m WHERE m.folderId = f.id AND " + VISIBLE_M + " AND " + READ_M + " = 0 AND " + COUNTED_ONCE +
                " AND (:hideStarred = 0 OR f.role <> 'INBOX' OR " + STAR_M + " = 0)) AS unread, " +
            "f.syncedAt AS syncedAt, (f.syncedUpTo IS NULL) AS loading, " +
            "(f.serverMessages IS NOT NULL AND f.serverMessages <= " +
            "(SELECT COUNT(*) FROM mails s WHERE s.folderId = f.id AND s.remoteId IS NOT NULL)) AS complete, " +
            "(SELECT COUNT(*) FROM mails m WHERE m.folderId = f.id AND " + VISIBLE_M + " AND " + COUNTED_ONCE + ") AS total, " +
            "(SELECT COUNT(*) FROM mails m WHERE m.folderId = f.id AND " + STARRED_ONCE + ") AS starred " +
            "FROM folders f WHERE f.selectable = 1 ORDER BY f.accountId, f.id",
    )
    fun rows(hideStarred: Int): Flow<List<FolderRow>>

    @Query(
        "SELECT id, accountId, name, role, (syncedUpTo IS NOT NULL AND backfillTo IS 0) AS done, syncedAt " +
            "FROM folders WHERE selectable = 1 AND accountId IN (:accountIds) ORDER BY id",
    )
    fun firstFetchFolders(accountIds: Set<String>): Flow<List<FirstFetchFolder>>
}
