package com.prudii.mail.mail

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.pop3.Pop3Files
import com.prudii.mail.mail.pop3.Pop3Store
import com.prudii.mail.mail.pop3.parseRawMail
import java.io.File
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L

@RunWith(RobolectricTestRunner::class)
class MailContentLoaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var files: Pop3Files
    private lateinit var pop3: Pop3Store
    private lateinit var store: MailStore
    private var config: ImapConfig? = null
    private val pdf = Random(3).nextBytes(3 shl 20)

    private fun loader() = DefaultMailContentLoader(
        db, store, AccountLocks(), AngusImapClient(), { config }, GraphCalls(NoTokens, NoGraph), files, Dispatchers.Unconfined,
    )

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("loader.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "loader.db").allowMainThreadQueries().build()
        store = MailStore(db)
        files = Pop3Files(tmp.newFolder("pop3"))
        pop3 = Pop3Store(db, store, files) { NOW }
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0)) }
    }

    @After fun tearDown() { db.close() }

    private fun source(): ByteArray {
        val body = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(pdf)
        return ("From: A <a@example.test>\r\nSubject: s\r\nMessage-ID: <1@example.test>\r\nMIME-Version: 1.0\r\n" +
            "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nhello\r\n--b\r\n" +
            "Content-Type: application/pdf; name=\"../../x.pdf\"\r\nContent-Disposition: attachment; filename=\"../../x.pdf\"\r\n" +
            "Content-Transfer-Encoding: base64\r\n\r\n$body\r\n--b--\r\n").toByteArray()
    }

    private fun stored(): Pair<Long, AttachmentInfo> = runBlocking {
        pop3.folders("a")
        val file = files.write("a", "u1.eml") { it.write(source()) }
        val mail = parseRawMail(files.file("a", "u1.eml"), "u1", NOW)
        val row = Pop3MailEntity(
            accountId = "a", uidl = "x", mailId = null, messageId = null, date = NOW, source = null, sha256 = null,
            state = Pop3State.OPEN, quiet = false, matched = false, fetchedAt = null,
        )
        pop3.save(row, file, mail) to mail.attachments.single()
    }

    @Test fun pop3WithoutNetwork() = runBlocking {
        val (id, part) = stored()
        val target = File(tmp.root, "out/1")
        assertEquals(PartResult.Ready(target), loader().part(id, part, target) { })
        assertArrayEquals(pdf, target.readBytes())
        assertFalse(db.mailDao().byId(id)!!.read)
        assertFalse(File(tmp.root, "out/1.part").exists())
    }

    @Test fun cancelLeavesNothing() {
        val (id, part) = stored()
        val target = File(tmp.root, "out/2")
        assertThrows(CancellationException::class.java) {
            runBlocking { loader().part(id, part, target) { if (it > pdf.size / 2) throw CancellationException("stop") } }
        }
        assertFalse(target.exists())
        assertFalse(File(tmp.root, "out/2.part").exists())
        assertEquals(PartResult.Ready(target), runBlocking { loader().part(id, part, target) { } })
        assertArrayEquals(pdf, target.readBytes())
    }

    @Test fun missingSourceIsGone() = runBlocking {
        val (id, part) = stored()
        // Pointing the row elsewhere is the same as a deleted file (Windows keeps the parsed file locked).
        val row = db.pop3MailDao().byMailId(id)!!
        db.pop3MailDao().update(row.copy(source = "gone.eml"))
        assertEquals(PartResult.Gone, loader().part(id, part, File(tmp.root, "y")) { })
        assertFalse(File(tmp.root, "y").exists())
        assertEquals(PartResult.Gone, loader().part(99, part, File(tmp.root, "z")) { })
    }

    private suspend fun imapMail(): Pair<Long, AttachmentInfo> {
        db.accountDao().insertAccount(AccountEntity("i", AccountKind.IMAP, "i", 0, 0))
        store.putFolders("i", listOf(RemoteFolder("INBOX", "Inbox", FolderRole.INBOX, true)))
        val folder = db.folderDao().folders("i").single()
        val part = AttachmentInfo("a.pdf", 10, part = "2", mime = "application/pdf", encoding = "BASE64")
        val mail = NewMail("7", "<7@example.test>", null, "s", "", "", "", NOW, MailFlags(false, false), listOf(part), "t", null)
        return store.putPage(folder, listOf(mail)).single() to part
    }

    @Test fun imapNeedsLoginAndOffline() = runBlocking {
        val (id, part) = imapMail()
        assertEquals(PartResult.NeedsLogin, loader().part(id, part, File(tmp.root, "i1")) { })
        config = ImapConfig("localhost", 1, "u", ImapAuth.Password("p"))
        assertEquals(PartResult.Offline, loader().part(id, part, File(tmp.root, "i2")) { })
        assertFalse(File(tmp.root, "i2").exists())
    }

    @Test fun oldRowGetsItsPartsAndKeepsItsMarks() = runBlocking {
        val (id, _) = stored()
        db.mailDao().setFlags(id, true, true)
        db.openHelper.writableDatabase.execSQL("UPDATE mails SET complete = 0, attachments = '[]', inlineParts = '[]' WHERE id = $id")
        assertTrue(loader().complete(id))
        val row = db.mailDao().byId(id)!!
        assertTrue(row.complete)
        assertTrue(row.read && row.starred)
        assertEquals(1, row.attachments.size)
        assertEquals("1", row.attachments.single().part)
    }
}
