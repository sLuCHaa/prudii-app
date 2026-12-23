package com.prudii.mail.mail.pop3

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteMailRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L
private const val RAW =
    "Message-ID: <m1@example.test>\r\nDate: Mon, 01 Jan 2024 10:00:00 +0000\r\nFrom: f <f@example.test>\r\nSubject: s\r\n\r\nbody"

@RunWith(RobolectricTestRunner::class)
class Pop3ActionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var files: Pop3Files
    private lateinit var pop3: Pop3Store
    private lateinit var actions: Pop3Actions
    private lateinit var uuid: String
    private lateinit var stored: StoredFile

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("pop3-actions.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "pop3-actions.db").allowMainThreadQueries().build()
        files = Pop3Files(tmp.newFolder("pop3"))
        pop3 = Pop3Store(db, MailStore(db), files, { NOW })
        actions = Pop3Actions(db, files)
        runBlocking {
            db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0))
            uuid = java.util.UUID.randomUUID().toString()
            stored = files.write("a", "$uuid.eml") { it.write(RAW.toByteArray()) }
            val mail = parseRawMail(files.file("a", stored.name), uuid, NOW)
            val open = Pop3MailEntity(
                accountId = "a", uidl = "u1", mailId = null, messageId = null, date = null, source = null, sha256 = null,
                state = Pop3State.OPEN, quiet = false, matched = false, fetchedAt = null,
            )
            pop3.save(open, stored, mail)
        }
    }

    @After fun tearDown() { db.close() }

    private fun ref(folder: String = "INBOX") = RemoteMailRef(folder, uuid, "<m1@example.test>", 0)
    private fun row() = runBlocking { db.pop3MailDao().forAccount("a").single() }
    private fun mailCount() = runBlocking { db.accountDao().mailCount("a") }

    @Test fun actionsWithoutNetwork() = runBlocking {
        val before = row()
        assertEquals(ActionResult.Done, actions.markRead("a", ref(), true))
        assertEquals(ActionResult.Done, actions.markRead("a", ref(), false))
        assertEquals(ActionResult.Done, actions.star("a", ref(), true))
        for (target in listOf("ARCHIVE", "TRASH", "INBOX")) {
            assertEquals(ActionResult.Moved(uuid), actions.move("a", ref(), target))
        }
        // Nothing of this changes the row or the source: taking an action back has nothing to undo on the server.
        assertEquals(before, row())
        assertTrue(files.complete("a", stored.name, stored.sha256))
        assertEquals(1, mailCount())
    }

    @Test fun moveToUnknownFolderIsRefused() = runBlocking {
        assertEquals(ActionResult.Refused, actions.move("a", ref(), "Elsewhere"))
        assertEquals(ActionResult.Refused, actions.move("a", ref(), ""))
        assertEquals(Pop3State.STORED, row().state)
    }

    @Test fun deleteLeavesMarker() = runBlocking {
        // The parser may still hold the file until the next collection; Windows cannot delete an open file.
        System.gc()
        Thread.sleep(200)
        System.runFinalization()
        val before = row()
        assertEquals(ActionResult.Done, actions.delete("a", ref("TRASH")))
        val marker = row()
        assertEquals(before.id, marker.id)
        assertEquals(Pop3State.DELETED, marker.state)
        assertEquals("u1", marker.uidl)
        assertEquals(before.messageId, marker.messageId)
        assertEquals(before.date, marker.date)
        assertEquals(stored.sha256, marker.sha256)
        assertNotNull(marker.sha256)
        assertNull(marker.source)
        assertFalse(files.file("a", stored.name).exists())
        // The mail row itself is removed by the queue after Done, as for every account kind; asking again is harmless.
        assertEquals(ActionResult.Gone, actions.delete("a", ref("TRASH")))
        assertEquals(Pop3State.DELETED, row().state)
    }

    @Test fun deleteOfUnknownMailIsGone() = runBlocking {
        val other = RemoteMailRef("INBOX", "no-such-id", null, 0)
        assertEquals(ActionResult.Gone, actions.delete("a", other))
        assertEquals(Pop3State.STORED, row().state)
        assertTrue(files.file("a", stored.name).exists())
    }
}
