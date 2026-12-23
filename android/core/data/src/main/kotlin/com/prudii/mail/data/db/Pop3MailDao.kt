package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

@Dao
interface Pop3MailDao {
    @Insert suspend fun insert(mail: Pop3MailEntity): Long

    @Query("SELECT * FROM pop3_mails WHERE accountId = :accountId AND uidl = :uidl")
    suspend fun byUidl(accountId: String, uidl: String): Pop3MailEntity?

    @Query("SELECT * FROM pop3_mails WHERE mailId = :mailId")
    suspend fun byMailId(mailId: Long): Pop3MailEntity?

    @Query("SELECT * FROM pop3_mails WHERE accountId = :accountId AND source = :source")
    suspend fun bySource(accountId: String, source: String): Pop3MailEntity?

    @Query("SELECT * FROM pop3_mails WHERE accountId = :accountId")
    suspend fun forAccount(accountId: String): List<Pop3MailEntity>

    @Query("SELECT COUNT(*) FROM pop3_mails WHERE accountId = :accountId AND state = :state")
    suspend fun count(accountId: String, state: Pop3State): Int

    @Query("DELETE FROM pop3_mails WHERE id = :id")
    suspend fun delete(id: Long)

    @Update suspend fun update(mail: Pop3MailEntity)

    /** The mails stay; the server's numbering is not known any more. */
    @Query("UPDATE pop3_mails SET uidl = NULL WHERE accountId = :accountId")
    suspend fun forgetUidls(accountId: String)

    /** Every entry of the account; the account row stays. */
    @Query("DELETE FROM pop3_mails WHERE accountId = :accountId")
    suspend fun deleteAll(accountId: String)

    /** Entries that only wait for a fetch from the old server. */
    @Query("DELETE FROM pop3_mails WHERE accountId = :accountId AND state IN ('OPEN', 'OLDER')")
    suspend fun deleteUnfetched(accountId: String)
}
