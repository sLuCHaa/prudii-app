package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.prudii.mail.data.AccountKind

/** A mirror of an account kept in the proto settings; it only gives mails a name and a colour. */
@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val kind: AccountKind,
    val name: String,
    val color: Int,
    val position: Int,
)
