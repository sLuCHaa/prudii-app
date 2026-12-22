package com.prudii.mail.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import org.json.JSONArray
import org.json.JSONObject

@Database(
    entities = [AccountEntity::class, FolderEntity::class, MailEntity::class, MailBodyEntity::class, MailFts::class, PendingOpEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun mailDao(): MailDao
    abstract fun folderDao(): FolderDao
    abstract fun pendingOpDao(): PendingOpDao
}

class Converters {
    @TypeConverter
    fun fromAttachments(list: List<AttachmentInfo>): String =
        JSONArray(list.map { JSONObject().put("n", it.name).put("b", it.bytes) }).toString()

    @TypeConverter
    fun toAttachments(text: String): List<AttachmentInfo> {
        val array = JSONArray(text)
        return List(array.length()) { array.getJSONObject(it).let { o -> AttachmentInfo(o.getString("n"), o.getLong("b")) } }
    }
}

/** Never falls back to a fresh database: a missing migration must fail loudly. */
fun openDatabase(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "prudii.db").build()
