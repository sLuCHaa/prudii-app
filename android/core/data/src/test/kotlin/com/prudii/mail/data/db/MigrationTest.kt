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
