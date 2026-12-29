package com.prudii.mail.data.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun seedVersion1(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO accounts (id, kind, name, color, position) VALUES ('a', 'IMAP', 'name', 5, 0)")
        db.execSQL(
            "INSERT INTO folders (id, accountId, path, name, role, selectable, uidValidity, syncedUpTo, backfillTo, serverUidNext, serverMessages, flagsCheckedAt, syncedAt) " +
                "VALUES (1, 'a', 'INBOX', 'Inbox', 'INBOX', 1, 7, 30, 0, 31, 3, 11, 12)",
        )
        db.execSQL(
            "INSERT INTO folders (id, accountId, path, name, role, selectable, uidValidity, syncedUpTo, backfillTo, serverUidNext, serverMessages, flagsCheckedAt, syncedAt) " +
                "VALUES (2, 'a', 'Sent', 'Sent', 'SENT', 1, NULL, NULL, NULL, NULL, NULL, NULL, NULL)",
        )
        for (i in 1..3) {
            db.execSQL(
                "INSERT INTO mails (id, accountId, folderId, remoteId, messageId, gmailId, subject, fromName, fromAddress, recipients, receivedAt, preview, read, starred, attachments) " +
                    "VALUES ($i, 'a', 1, '$i', 'm$i', NULL, 'subject $i', 'from', 'from@example.test', 'to@example.test', ${i * 100}, 'preview $i', ${i % 2}, 0, '[]')",
            )
            db.execSQL("INSERT INTO mail_bodies (mailId, subject, sender, text, html) VALUES ($i, 'subject $i', 'from', 'text $i', NULL)")
        }
        db.execSQL(
            "INSERT INTO pending_ops (id, accountId, mailId, type, value, targetFolderId, revision, started, attempts, state, reason, notBefore, createdAt) " +
                "VALUES (1, 'a', 1, 'READ', 1, NULL, 2, 1, 3, 'WAITING', NULL, 9, 8)",
        )
        db.execSQL(
            "INSERT INTO pending_ops (id, accountId, mailId, type, value, targetFolderId, revision, started, attempts, state, reason, notBefore, createdAt) " +
                "VALUES (2, 'a', 2, 'MOVE', NULL, 2, 1, 0, 10, 'FAILED', 'REFUSED', 0, 7)",
        )
    }

    @Test fun migrationKeepsEverything() {
        val name = context.getDatabasePath("migrate.db").path
        helper.createDatabase(name, 1).apply { seedVersion1(this); close() }
        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)

        db.query("SELECT id, uidValidity, syncedUpTo, backfillTo, serverUidNext, serverMessages, flagsCheckedAt, syncedAt, syncLink, reloadSince FROM folders ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(listOf(1L, 7L, 30L, 0L, 31L, 3L, 11L, 12L), (0..7).map { c.getLong(it) })
            assertTrue(c.isNull(8) && c.isNull(9))
            assertTrue(c.moveToNext())
            assertEquals(2L, c.getLong(0))
            assertTrue(c.isNull(1) && c.isNull(8) && c.isNull(9))
        }
        db.query("SELECT id, remoteId, subject, receivedAt, read, preview, seenAt FROM mails ORDER BY id").use { c ->
            for (i in 1..3) {
                assertTrue(c.moveToNext())
                assertEquals(i.toLong(), c.getLong(0))
                assertEquals("$i", c.getString(1))
                assertEquals("subject $i", c.getString(2))
                assertEquals(i * 100L, c.getLong(3))
                assertEquals((i % 2).toLong(), c.getLong(4))
                assertEquals("preview $i", c.getString(5))
                assertTrue(c.isNull(6))
            }
        }
        db.query("SELECT text FROM mail_bodies ORDER BY mailId").use { c ->
            assertEquals(3, c.count)
            c.moveToFirst(); assertEquals("text 1", c.getString(0))
        }
        db.query("SELECT id, type, value, revision, started, attempts, state, reason, notBefore, createdAt, targetFolderId FROM pending_ops ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("READ", c.getString(1)); assertEquals(1L, c.getLong(2)); assertEquals(2L, c.getLong(3))
            assertEquals(1L, c.getLong(4)); assertEquals(3L, c.getLong(5)); assertEquals("WAITING", c.getString(6)); assertTrue(c.isNull(7))
            assertEquals(9L, c.getLong(8)); assertEquals(8L, c.getLong(9))
            assertTrue(c.moveToNext())
            assertEquals("MOVE", c.getString(1)); assertEquals(10L, c.getLong(5)); assertEquals("FAILED", c.getString(6))
            assertEquals("REFUSED", c.getString(7)); assertEquals(2L, c.getLong(10))
        }
        db.query("SELECT COUNT(*) FROM accounts").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM pop3_mails").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.close()
    }

    @Test fun migration2To3AddsOnly() {
        val name = context.getDatabasePath("migrate3.db").path
        helper.createDatabase(name, 1).apply { seedVersion1(this); close() }
        helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2).close()
        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3)
        db.query("SELECT COUNT(*), SUM(unannounced) FROM mails").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(3, c.getInt(0)); assertEquals(0, c.getInt(1))
        }
        db.query("SELECT COUNT(*), COUNT(olderBound), MIN(syncedAt) FROM folders").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(2, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(12, c.getInt(2))
        }
        db.query("SELECT COUNT(*) FROM pending_ops").use { c -> c.moveToFirst(); assertEquals(2, c.getInt(0)) }
        db.close()
    }

    private fun seedVersion3(db: SupportSQLiteDatabase) {
        val kinds = listOf("IMAP", "GMAIL", "OUTLOOK", "POP3")
        kinds.forEachIndexed { i, kind ->
            db.execSQL("INSERT INTO accounts (id, kind, name, color, position) VALUES ('k$i', '$kind', 'name', 5, $i)")
            db.execSQL(
                "INSERT INTO folders (id, accountId, path, name, role, selectable) VALUES (${i + 1}, 'k$i', 'INBOX', 'Inbox', 'INBOX', 1)",
            )
            val attachments = if (i == 0) """[{"n":"a.pdf","b":3}]""" else "[]"
            val html = if (i == 1) "'<p>html $i</p>'" else "NULL"
            db.execSQL(
                "INSERT INTO mails (id, accountId, folderId, remoteId, messageId, gmailId, subject, fromName, fromAddress, recipients, receivedAt, preview, read, starred, attachments, unannounced) " +
                    "VALUES (${i + 1}, 'k$i', ${i + 1}, 'r$i', '<m$i@example.test>', NULL, 'subject $i', 'from', 'from@example.test', 'to@example.test', ${i * 100}, 'preview $i', 0, 0, '$attachments', 1)",
            )
            db.execSQL("INSERT INTO mail_bodies (mailId, subject, sender, text, html) VALUES (${i + 1}, 'subject $i', 'from', 'zebra$i text', $html)")
        }
        db.execSQL(
            "INSERT INTO pending_ops (id, accountId, mailId, type, value, targetFolderId, revision, started, attempts, state, reason, notBefore, createdAt) " +
                "VALUES (1, 'k0', 1, 'READ', 1, NULL, 2, 1, 3, 'WAITING', NULL, 9, 8)",
        )
        db.execSQL(
            "INSERT INTO pop3_mails (id, accountId, uidl, mailId, messageId, date, source, sha256, state, quiet, matched, fetchedAt) " +
                "VALUES (1, 'k3', 'u1', 4, '<m3@example.test>', 300, 'file1', 'abc', 'STORED', 0, 0, 5)",
        )
    }

    private fun checkVersion4(db: SupportSQLiteDatabase) {
        db.query(
            "SELECT id, messageId, threadKey, replyTo, headers, inlineParts, complete, scamLevel, scamReasons, attachments, subject, preview, unannounced FROM mails ORDER BY id",
        ).use { c ->
            for (i in 0..3) {
                assertTrue(c.moveToNext())
                assertEquals("<m$i@example.test>", c.getString(1))
                assertEquals("<m$i@example.test>", c.getString(2))
                assertEquals("[]", c.getString(3)); assertEquals("{}", c.getString(4)); assertEquals("[]", c.getString(5))
                assertEquals(0L, c.getLong(6)); assertTrue(c.isNull(7)); assertEquals("[]", c.getString(8))
                assertEquals(if (i == 0) """[{"n":"a.pdf","b":3}]""" else "[]", c.getString(9))
                assertEquals("subject $i", c.getString(10)); assertEquals("preview $i", c.getString(11)); assertEquals(1L, c.getLong(12))
            }
        }
        db.query("SELECT html FROM mail_bodies WHERE mailId = 2").use { c -> c.moveToFirst(); assertEquals("<p>html 1</p>", c.getString(0)) }
        db.query("SELECT COUNT(*) FROM pending_ops WHERE mailId = 1 AND type = 'READ' AND attempts = 3").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT source, sha256, mailId FROM pop3_mails").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("file1", c.getString(0)); assertEquals("abc", c.getString(1)); assertEquals(4L, c.getLong(2))
        }
        for (i in 0..3) {
            db.query("SELECT docid FROM mail_fts WHERE mail_fts MATCH 'zebra$i'").use { c -> assertTrue(c.moveToFirst()); assertEquals(i + 1L, c.getLong(0)) }
        }
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_mails_accountId_threadKey'").use { c -> assertEquals(1, c.count) }
        db.query("SELECT COUNT(*) FROM mails WHERE complete = 1").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    @Test fun migrate3To4() {
        val name = context.getDatabasePath("migrate4.db").path
        helper.createDatabase(name, 3).apply { seedVersion3(this); close() }
        val db = helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4)
        checkVersion4(db)
        db.close()
    }

    @Test fun migrate1To4() {
        val name = context.getDatabasePath("migrate14.db").path
        helper.createDatabase(name, 1).apply { seedVersion1(this); close() }
        val db = helper.runMigrationsAndValidate(name, 4, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
        db.query("SELECT COUNT(*), COUNT(threadKey), SUM(complete) FROM mails").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(3, c.getInt(0)); assertEquals(3, c.getInt(1)); assertEquals(0, c.getInt(2))
        }
        db.query("SELECT threadKey FROM mails WHERE id = 2").use { c -> c.moveToFirst(); assertEquals("m2", c.getString(0)) }
        db.close()
    }

    private fun checkVersion5(db: SupportSQLiteDatabase) {
        db.query("SELECT id, subject, preview, attachments, inReplyTo, `references` FROM mails ORDER BY id").use { c ->
            for (i in 0..3) {
                assertTrue(c.moveToNext())
                assertEquals(i + 1L, c.getLong(0)); assertEquals("subject $i", c.getString(1)); assertEquals("preview $i", c.getString(2))
                assertEquals(if (i == 0) """[{"n":"a.pdf","b":3}]""" else "[]", c.getString(3))
                assertTrue(c.isNull(4)); assertEquals("[]", c.getString(5))
            }
        }
        db.query("SELECT html FROM mail_bodies WHERE mailId = 2").use { c -> c.moveToFirst(); assertEquals("<p>html 1</p>", c.getString(0)) }
        db.query("SELECT COUNT(*) FROM accounts").use { c -> c.moveToFirst(); assertEquals(4, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM pending_ops WHERE mailId = 1 AND type = 'READ' AND attempts = 3").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT source, sha256, mailId FROM pop3_mails").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("file1", c.getString(0)); assertEquals("abc", c.getString(1)); assertEquals(4L, c.getLong(2))
        }
        for (table in listOf("drafts", "draft_files", "outbox", "outbox_cleanup")) {
            db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); assertEquals(table, 0, c.getInt(0)) }
        }
        for (i in 0..3) {
            db.query("SELECT docid FROM mail_fts WHERE mail_fts MATCH 'zebra$i'").use { c -> assertTrue(c.moveToFirst()); assertEquals(i + 1L, c.getLong(0)) }
        }
    }

    @Test fun migrate4To5() {
        val name = context.getDatabasePath("migrate5.db").path
        helper.createDatabase(name, 4).apply { seedVersion3(this); close() }
        val db = helper.runMigrationsAndValidate(name, 5, true, MIGRATION_4_5)
        checkVersion5(db)
        db.close()
    }

    @Test fun migrate1To5() {
        val name = context.getDatabasePath("migrate15.db").path
        helper.createDatabase(name, 1).apply { seedVersion1(this); close() }
        val db = helper.runMigrationsAndValidate(name, 5, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
        db.query("SELECT COUNT(*), COUNT(inReplyTo), SUM(`references` = '[]') FROM mails").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(3, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(3, c.getInt(2))
        }
        db.query("SELECT COUNT(*) FROM drafts").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.close()
    }

    @Test fun migrate5To6() {
        val name = context.getDatabasePath("migrate6.db").path
        helper.createDatabase(name, 5).apply { seedVersion1(this); close() }
        val db = helper.runMigrationsAndValidate(name, 6, true, MIGRATION_5_6)
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_mails_receivedAt_id'").use { c -> assertEquals(1, c.count) }
        db.query("SELECT COUNT(*), SUM(receivedAt) FROM mails").use { c -> c.moveToFirst(); assertEquals(3, c.getInt(0)); assertEquals(600, c.getInt(1)) }
        db.close()
    }

    @Test fun migrate6To7() {
        val name = context.getDatabasePath("migrate7.db").path
        helper.createDatabase(name, 6).apply { seedVersion1(this); close() }
        val db = helper.runMigrationsAndValidate(name, 7, true, MIGRATION_6_7)
        db.query("SELECT COUNT(*), COUNT(highestModSeq), COUNT(flagsFullAt), SUM(syncedUpTo) FROM folders").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(2, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(0, c.getInt(2)); assertEquals(30, c.getInt(3))
        }
        db.close()
    }

    @Test fun migrate7To8MarksOutlookMailsWithoutPartsIncomplete() {
        val name = context.getDatabasePath("migrate8.db").path
        helper.createDatabase(name, 7).apply {
            execSQL("INSERT INTO accounts (id, kind, name, color, position) VALUES ('o', 'OUTLOOK', 'name', 5, 0)")
            execSQL("INSERT INTO accounts (id, kind, name, color, position) VALUES ('i', 'IMAP', 'name', 5, 1)")
            execSQL("INSERT INTO folders (id, accountId, path, name, role, selectable) VALUES (1, 'o', 'INBOX', 'Inbox', 'INBOX', 1)")
            execSQL("INSERT INTO folders (id, accountId, path, name, role, selectable) VALUES (2, 'i', 'INBOX', 'Inbox', 'INBOX', 1)")
            // 1: Outlook, no parts. 2: Outlook with a file. 3: Outlook with an inline part only. 4: IMAP, no parts.
            val rows = listOf(Triple(1, "o", "[]" to "[]"), Triple(2, "o", """[{"n":"a.pdf","b":3}]""" to "[]"),
                Triple(3, "o", "[]" to """[{"n":"l.png","b":3}]"""), Triple(4, "i", "[]" to "[]"))
            rows.forEach { (id, account, parts) ->
                execSQL(
                    "INSERT INTO mails (id, accountId, folderId, remoteId, messageId, gmailId, subject, fromName, fromAddress, recipients, receivedAt, preview, read, starred, attachments, inlineParts, complete, unannounced, replyTo, headers, `references`) " +
                        "VALUES ($id, '$account', ${if (account == "o") 1 else 2}, 'r$id', NULL, NULL, 's', 'f', 'f@example.test', 't', $id, 'p', 0, 0, '${parts.first}', '${parts.second}', 1, 0, '[]', '{}', '[]')",
                )
            }
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 8, true, MIGRATION_7_8)
        db.query("SELECT id FROM mails WHERE complete = 0 ORDER BY id").use { c -> assertEquals(1, c.count); c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.close()
    }

    @Test fun openDatabaseMigrates() = runBlocking {
        helper.createDatabase(context.getDatabasePath("prudii.db").path, 1).apply { seedVersion1(this); close() }
        val db = openDatabase(context)
        try {
            assertEquals(1, db.accountDao().accounts().size)
            assertEquals(3, db.accountDao().mailCount("a"))
            assertEquals(2, db.accountDao().opCount("a"))
        } finally {
            db.close()
        }
    }
}
