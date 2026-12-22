package com.prudii.mail.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface Pop3MailDao {
    @Insert suspend fun insert(mail: Pop3MailEntity): Long

    @Query("SELECT * FROM pop3_mails WHERE accountId = :accountId AND uidl = :uidl")
    suspend fun byUidl(accountId: String, uidl: String): Pop3MailEntity?

    @Query("SELECT * FROM pop3_mails WHERE accountId = :accountId")
    suspend fun forAccount(accountId: String): List<Pop3MailEntity>

    @Query("SELECT COUNT(*) FROM pop3_mails WHERE accountId = :accountId AND state = :state")
    suspend fun count(accountId: String, state: Pop3State): Int
}
