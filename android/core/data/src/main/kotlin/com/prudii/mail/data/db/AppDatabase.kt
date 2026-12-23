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
    version = 3,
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
    fun fromAttachments(list: List<AttachmentInfo>): String =
        JSONArray(list.map { JSONObject().put("n", it.name).put("b", it.bytes) }).toString()

    @TypeConverter
    fun toAttachments(text: String): List<AttachmentInfo> {
        val array = JSONArray(text)
        return List(array.length()) { array.getJSONObject(it).let { o -> AttachmentInfo(o.getString("n"), o.getLong("b")) } }
    }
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

/** Never falls back to a fresh database: a missing migration must fail loudly. */
fun openDatabase(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "prudii.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
        .build()
