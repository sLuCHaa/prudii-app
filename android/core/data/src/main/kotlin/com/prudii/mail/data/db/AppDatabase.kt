package com.prudii.mail.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

@Database(
    entities = [AccountEntity::class, FolderEntity::class, MailEntity::class, MailBodyEntity::class, MailFts::class, PendingOpEntity::class, Pop3MailEntity::class],
    version = 4,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun mailDao(): MailDao
    abstract fun folderDao(): FolderDao
    abstract fun pendingOpDao(): PendingOpDao
    abstract fun pop3MailDao(): Pop3MailDao
}

class Converters {
    @TypeConverter
    fun fromAttachments(list: List<AttachmentInfo>): String = JSONArray(
        list.map {
            // Old rows only know n and b; the rest is written when there is something to say.
            JSONObject().put("n", it.name).put("b", it.bytes).put("m", it.mime)
                .apply { it.part?.let { p -> put("p", p) }; it.contentId?.let { c -> put("c", c) }; it.encoding?.let { e -> put("e", e) } }
        },
    ).toString()

    @TypeConverter
    fun toAttachments(text: String): List<AttachmentInfo> {
        val array = JSONArray(text)
        return List(array.length()) {
            array.getJSONObject(it).let { o ->
                AttachmentInfo(
                    o.getString("n"), o.getLong("b"), o.optString("p").takeIf { s -> o.has("p") && !o.isNull("p") && s.isNotEmpty() },
                    if (o.has("m")) o.getString("m") else "application/octet-stream",
                    if (o.has("c")) o.getString("c") else null, if (o.has("e")) o.getString("e") else null,
                )
            }
        }
    }

    @TypeConverter
    fun fromStrings(list: List<String>): String = JSONArray(list).toString()

    @TypeConverter
    fun toStrings(text: String): List<String> = JSONArray(text).let { a -> List(a.length()) { a.getString(it) } }

    @TypeConverter
    fun fromMap(map: Map<String, String>): String = JSONObject(map).toString()

    @TypeConverter
    fun toMap(text: String): Map<String, String> = JSONObject(text).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
}

/** Schema 2: Outlook cursors, a lookup over the account's remote ids, and the POP3 table. Adds only; nothing is rewritten. */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `folders` ADD COLUMN `syncLink` TEXT")
        db.execSQL("ALTER TABLE `folders` ADD COLUMN `reloadSince` INTEGER")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `seenAt` INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_mails_accountId_remoteId` ON `mails` (`accountId`, `remoteId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `pop3_mails` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `accountId` TEXT NOT NULL, `uidl` TEXT, " +
                "`mailId` INTEGER, `messageId` TEXT, `date` INTEGER, `source` TEXT, `sha256` TEXT, `state` TEXT NOT NULL, `quiet` INTEGER NOT NULL, " +
                "`matched` INTEGER NOT NULL, `fetchedAt` INTEGER, FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_pop3_mails_accountId_uidl` ON `pop3_mails` (`accountId`, `uidl`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pop3_mails_mailId` ON `pop3_mails` (`mailId`)")
    }
}

/** Schema 3: the "not yet announced" mark of a mail and the lower bound of "load older" of a folder. Adds only. */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `unannounced` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `folders` ADD COLUMN `olderBound` INTEGER")
    }
}

/**
 * Schema 4: threads, reply-to, headers, inline parts, scam result and the "complete" mark. Adds only. Old rows get
 * `threadKey = messageId` and `complete = 0`; their details are fetched when the mail is opened.
 */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `threadKey` TEXT")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `replyTo` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `headers` TEXT NOT NULL DEFAULT '{}'")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `inlineParts` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `complete` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `scamLevel` TEXT")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `scamReasons` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("UPDATE `mails` SET `threadKey` = `messageId`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_mails_accountId_threadKey` ON `mails` (`accountId`, `threadKey`)")
    }
}

/** Never falls back to a fresh database: a missing migration must fail loudly. */
fun openDatabase(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "prudii.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
        .build()
