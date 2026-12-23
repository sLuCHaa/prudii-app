package com.prudii.mail.mail.pop3

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L
private const val HOUR = 3_600_000L

private class FullDiskStore(db: AppDatabase) : MailStore(db) {
    var full = false
    override suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean): List<Long> {
        if (full) throw SQLiteFullException("full")
        return super.putPage(folder, mails, announce)
    }
}

@RunWith(RobolectricTestRunner::class)
class Pop3StoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var mails: FullDiskStore
    private lateinit var files: Pop3Files
    private lateinit var pop3: Pop3Store

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("pop3-store.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "pop3-store.db").allowMainThreadQueries().build()
        mails = FullDiskStore(db)
        files = Pop3Files(tmp.newFolder("pop3"))
        pop3 = Pop3Store(db, mails, files, { NOW })
        runBlocking {
            db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0))
            db.accountDao().insertAccount(AccountEntity("b", AccountKind.POP3, "b", 0, 0))
        }
    }

    @After fun tearDown() { db.close() }

    private fun dir(account: String) = File(tmp.root, "pop3/$account")
    private fun names(account: String) = dir(account).list()?.sorted().orEmpty()
    private fun mailCount(account: String = "a") = runBlocking { db.accountDao().mailCount(account) }

    private fun newMail(id: String) = NewMail(
        remoteId = id, messageId = "<$id@example.test>", gmailId = null, subject = "s", fromName = "f", fromAddress = "f@example.test",
        recipients = "", receivedAt = NOW - HOUR, flags = MailFlags(read = false, starred = false), attachments = emptyList(),
        text = "t", html = null,
    )

    private fun row(uidl: String?, state: Pop3State, mailId: Long? = null, account: String = "a") = Pop3MailEntity(
        accountId = account, uidl = uidl, mailId = mailId, messageId = null, date = null, source = null, sha256 = null,
        state = state, quiet = false, matched = false, fetchedAt = null,
    )

    private suspend fun fetch(uuid: String, uidl: String, account: String = "a"): Long {
        val stored = files.write(account, "$uuid.eml") { it.write("Subject: s\r\n\r\nbody".toByteArray()) }
        val item = row(uidl, Pop3State.OPEN, account = account)
        return pop3.save(item, stored, newMail(uuid))
    }

    @Test fun foldersOnce() = runBlocking {
        val first = pop3.folders("a")
        assertEquals(setOf(FolderRole.INBOX, FolderRole.ARCHIVE, FolderRole.TRASH, FolderRole.SENT), first.keys)
        assertEquals(first, pop3.folders("a"))
        assertEquals(4, db.folderDao().folders("a").size)
    }

    @Test fun saveWritesBoth() = runBlocking {
        pop3.folders("a")
        val id = fetch("u1", "x1")
        val mail = db.mailDao().byId(id)!!
        assertEquals("u1", mail.remoteId)
        assertEquals(pop3.folders("a").getValue(FolderRole.INBOX).id, mail.folderId)
        val item = db.pop3MailDao().byUidl("a", "x1")!!
        assertEquals(Pop3State.STORED, item.state)
        assertEquals(id, item.mailId)
        assertEquals("u1.eml", item.source)
        assertEquals(NOW, item.fetchedAt)
        assertTrue(files.complete("a", "u1.eml", item.sha256!!))
    }

    @Test fun noHalfFile() = runBlocking {
        assertThrows(IOException::class.java) {
            runBlocking {
                files.write("a", "u.eml") {
                    it.write(ByteArray(100))
                    throw IOException("boom")
                }
            }
        }
        assertEquals(emptyList<String>(), names("a"))
    }

    @Test fun killAfterRename() = runBlocking {
        pop3.folders("a")
        // The process died after the rename: the file is there, the row is not.
        val lost = files.write("a", "lost.eml") { it.write("x".toByteArray()) }
        assertEquals(0, mailCount())
        // The next run fetches again.
        fetch("again", "x1")
        assertEquals(1, mailCount())
        assertEquals(listOf("again.eml", "lost.eml"), names("a"))
        val file = File(dir("a"), lost.name)
        file.setLastModified(NOW - 23 * HOUR)
        files.sweep("a", setOf("again.eml"), NOW)
        assertTrue(file.exists())
        file.setLastModified(NOW - 25 * HOUR)
        files.sweep("a", setOf("again.eml"), NOW)
        assertFalse(file.exists())
        assertEquals(listOf("again.eml"), names("a"))
    }

    @Test fun sweepKeepsKnown() = runBlocking {
        files.write("a", "k.eml") { it.write("x".toByteArray()) }
        File(dir("a"), "k.eml").setLastModified(NOW - 100 * HOUR)
        files.sweep("a", setOf("k.eml"), NOW)
        assertEquals(listOf("k.eml"), names("a"))
    }

    @Test fun fullDiskFile() = runBlocking {
        pop3.folders("a")
        val open = row("x1", Pop3State.OPEN)
        db.pop3MailDao().insert(open)
        assertThrows(IOException::class.java) {
            runBlocking { files.write("a", "u.eml") { throw IOException("No space left on device") } }
        }
        assertEquals(Pop3State.OPEN, db.pop3MailDao().byUidl("a", "x1")!!.state)
        assertEquals(0, mailCount())
        assertEquals(emptyList<String>(), names("a"))
    }

    @Test fun fullDiskDatabase() = runBlocking {
        pop3.folders("a")
        db.pop3MailDao().insert(row("x1", Pop3State.OPEN))
        val item = db.pop3MailDao().byUidl("a", "x1")!!
        val stored = files.write("a", "u.eml") { it.write("x".toByteArray()) }
        mails.full = true
        assertThrows(SQLiteFullException::class.java) { runBlocking { pop3.save(item, stored, newMail("u")) } }
        assertEquals(Pop3State.OPEN, db.pop3MailDao().byUidl("a", "x1")!!.state)
        assertNull(db.pop3MailDao().byUidl("a", "x1")!!.mailId)
        assertEquals(0, mailCount())
        // Disk free again: the same row is saved, not a second one.
        mails.full = false
        pop3.save(item, stored, newMail("u"))
        assertEquals(1, mailCount())
        assertEquals(1, db.pop3MailDao().forAccount("a").size)
    }

    @Test fun complete() = runBlocking {
        val stored = files.write("a", "c.eml") { it.write("0123456789".toByteArray()) }
        assertTrue(files.complete("a", "c.eml", stored.sha256))
        assertFalse(files.complete("a", "missing.eml", stored.sha256))
        val file = File(dir("a"), "c.eml")
        file.writeBytes("01234".toByteArray())
        assertFalse(files.complete("a", "c.eml", stored.sha256))
        file.writeBytes("0123456780".toByteArray())
        assertFalse(files.complete("a", "c.eml", stored.sha256))
    }

    @Test fun forgetServer() = runBlocking {
        pop3.folders("a")
        repeat(5) { fetch("u$it", "x$it") }
        db.pop3MailDao().insert(row("old", Pop3State.OLDER))
        db.pop3MailDao().insert(row("open", Pop3State.OPEN))
        db.pop3MailDao().insert(row("gone", Pop3State.DELETED))
        val mailId = db.mailDao().byRemote(pop3.folders("a").getValue(FolderRole.INBOX).id, "u0")!!.id
        db.accountDao().insertOp(
            PendingOpEntity(
                accountId = "a", mailId = mailId, type = OpType.READ, value = true, targetFolderId = null, revision = 1, started = false,
                attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
            ),
        )
        db.pop3MailDao().insert(row("other", Pop3State.OPEN, account = "b"))

        pop3.forgetServer("a")

        assertEquals(5, mailCount())
        assertEquals(1, db.pendingOpDao().waitingCount("a"))
        val left = db.pop3MailDao().forAccount("a")
        assertEquals(6, left.size)
        assertTrue(left.all { it.uidl == null })
        assertTrue(left.none { it.state == Pop3State.OPEN || it.state == Pop3State.OLDER })
        // Another account is not touched.
        assertEquals("other", db.pop3MailDao().forAccount("b").single().uidl)
    }

    @Test fun accountsStayApart() = runBlocking {
        pop3.folders("a")
        pop3.folders("b")
        fetch("ua", "x", "a")
        fetch("ub", "x", "b")
        files.deleteAccount("a")
        assertEquals(emptyList<String>(), names("a"))
        assertEquals(listOf("ub.eml"), names("b"))
    }
}
