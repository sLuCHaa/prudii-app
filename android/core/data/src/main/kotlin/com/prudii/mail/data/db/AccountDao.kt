package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY position, id")
    suspend fun accounts(): List<AccountEntity>

    @Query("SELECT * FROM accounts ORDER BY position, id")
    fun accountsFlow(): Flow<List<AccountEntity>>

    @Insert suspend fun insertAccount(account: AccountEntity)

    @Update suspend fun updateAccount(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun deleteAccount(accountId: String)

    @Insert suspend fun insertFolder(folder: FolderEntity): Long

    @Insert suspend fun insertMail(mail: MailEntity): Long

    @Insert suspend fun insertBody(body: MailBodyEntity)

    @Insert suspend fun insertOp(op: PendingOpEntity): Long

    @Query("DELETE FROM mails WHERE id = :mailId")
    suspend fun deleteMail(mailId: Long)

    @Query("SELECT COUNT(*) FROM folders WHERE accountId = :accountId")
    suspend fun folderCount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM mails WHERE accountId = :accountId")
    suspend fun mailCount(accountId: String): Int

    /** Mails of the account; a Gmail mail that sits in two folders counts once. */
    @Query("SELECT COUNT(DISTINCT ifnull(gmailId, id)) FROM mails WHERE accountId = :accountId")
    fun loadedMails(accountId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM mail_bodies WHERE mailId IN (SELECT id FROM mails WHERE accountId = :accountId)")
    suspend fun bodyCount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM pending_ops WHERE accountId = :accountId")
    suspend fun opCount(accountId: String): Int

    /** [query] is an FTS4 MATCH expression. */
    @Query("SELECT docid FROM mail_fts WHERE mail_fts MATCH :query")
    suspend fun searchMailIds(query: String): List<Long>
}
