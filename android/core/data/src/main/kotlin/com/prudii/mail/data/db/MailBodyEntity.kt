package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "mail_bodies",
    foreignKeys = [ForeignKey(MailEntity::class, ["id"], ["mailId"], onDelete = ForeignKey.CASCADE)],
)
data class MailBodyEntity(
    @PrimaryKey val mailId: Long,
    val subject: String,
    val sender: String,
    val text: String,
    val html: String?,
)
