package com.prudii.mail.data.db

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions

@Fts4(contentEntity = MailBodyEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "mail_fts")
data class MailFts(val subject: String, val sender: String, val text: String)
