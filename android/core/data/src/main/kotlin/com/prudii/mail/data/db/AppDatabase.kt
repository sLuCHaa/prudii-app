package com.prudii.mail.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.prudii.mail.rules.Recipient
import org.json.JSONArray
import org.json.JSONObject

@Database(
    entities = [
        AccountEntity::class, FolderEntity::class, MailEntity::class, MailBodyEntity::class, MailFts::class, PendingOpEntity::class, Pop3MailEntity::class,
        DraftEntity::class, DraftFileEntity::class, OutboxEntity::class, OutboxCleanupEntity::class,
    ],
    version = 8,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun mailDao(): MailDao
    abstract fun folderDao(): FolderDao
    abstract fun pendingOpDao(): PendingOpDao
    abstract fun pop3MailDao(): Pop3MailDao
    abstract fun draftDao(): DraftDao
    abstract fun outboxDao(): OutboxDao
}

class Converters {
    @TypeConverter
    fun fromAttachments(list: List<AttachmentInfo>): String = JSONArray(
        list.map {
            // Old rows only know n and b; the rest is written when there is something to say.
            JSONObject().put("n", it.name).put("b", it.bytes).put("m", it.mime)
                .apply { it.part?.let { p -> put("p", p) }; it.contentId?.let { c -> put("c", c) }; it.encoding?.let { e -> put("e", e) }; it.location?.let { l -> put("l", l) } }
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
                    if (o.has("l")) o.getString("l") else null,
                )
            }
        }
    }

    @TypeConverter
    fun fromStrings(list: List<String>): String = JSONArray(list).toString()

    @TypeConverter
    fun toStrings(text: String): List<String> = JSONArray(text).let { a -> List(a.length()) { a.getString(it) } }

    @TypeConverter
    fun fromRecipients(list: List<Recipient>): String =
        JSONArray(list.map { JSONObject().put("a", it.address).put("n", it.name) }).toString()

    @TypeConverter
    fun toRecipients(text: String): List<Recipient> = JSONArray(text).let { a ->
        List(a.length()) { a.getJSONObject(it).let { o -> Recipient(o.getString("a"), o.optString("n")) } }
    }

    @TypeConverter
    fun fromAttachment(info: AttachmentInfo?): String? = info?.let { fromAttachments(listOf(it)) }

    @TypeConverter
    fun toAttachment(text: String?): AttachmentInfo? = text?.let { toAttachments(it).firstOrNull() }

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

/**
 * Schema 5: threading headers of a mail, drafts with their files, the outbox and the Outlook clean-up list. Adds only.
 * Old mails get no In-Reply-To and no References.
 */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `inReplyTo` TEXT")
        db.execSQL("ALTER TABLE `mails` ADD COLUMN `references` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `drafts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `accountId` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`originalId` INTEGER, `inReplyTo` TEXT, `references` TEXT NOT NULL, `to` TEXT NOT NULL, `cc` TEXT NOT NULL, `bcc` TEXT NOT NULL, " +
                "`subject` TEXT NOT NULL, `text` TEXT NOT NULL, `quoteText` TEXT, `quoteHtml` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_drafts_accountId` ON `drafts` (`accountId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `draft_files` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `draftId` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                "`mime` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `file` TEXT, `originalFile` TEXT, `originalBytes` INTEGER, `useOriginal` INTEGER NOT NULL, " +
                "`locationRemoved` INTEGER NOT NULL, `contentId` TEXT, `state` TEXT NOT NULL, `source` TEXT, " +
                "FOREIGN KEY(`draftId`) REFERENCES `drafts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_draft_files_draftId` ON `draft_files` (`draftId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `outbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `accountId` TEXT NOT NULL, `draftId` INTEGER NOT NULL, " +
                "`messageId` TEXT NOT NULL, `source` TEXT NOT NULL, `state` TEXT NOT NULL, `owner` TEXT, `handedOver` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                "`checks` INTEGER NOT NULL, `notBefore` INTEGER NOT NULL, `reason` TEXT, `remoteId` TEXT, `remoteReady` INTEGER NOT NULL, `filed` INTEGER NOT NULL, " +
                "`queuedAt` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`draftId`) REFERENCES `drafts`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_outbox_draftId` ON `outbox` (`draftId`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_outbox_messageId` ON `outbox` (`messageId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_accountId_state` ON `outbox` (`accountId`, `state`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `outbox_cleanup` (`accountId` TEXT NOT NULL, `remoteId` TEXT NOT NULL, PRIMARY KEY(`accountId`, `remoteId`), " +
                "FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
    }
}

/** Schema 6: an index over the time a mail came and its id, for the list of all inboxes and the neighbours in it. Adds only. */
val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_mails_receivedAt_id` ON `mails` (`receivedAt`, `id`)")
    }
}

/** Schema 7: the CONDSTORE change number of a folder and when its marks were last compared in full. Adds only. */
val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `folders` ADD COLUMN `highestModSeq` INTEGER")
        db.execSQL("ALTER TABLE `folders` ADD COLUMN `flagsFullAt` INTEGER")
    }
}

/**
 * Schema 8: no new column. Outlook mails stored without any part are marked incomplete: an attachment list that Graph
 * refused (a $select with contentId on the collection) left them so. Opening one fetches it again, once.
 */
val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "UPDATE `mails` SET `complete` = 0 WHERE `attachments` = '[]' AND `inlineParts` = '[]' AND " +
                "`accountId` IN (SELECT `id` FROM `accounts` WHERE `kind` = 'OUTLOOK')",
        )
    }
}

/** Never falls back to a fresh database: a missing migration must fail loudly. */
fun openDatabase(context: Context): AppDatabase =
    Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "prudii.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
        .build()
