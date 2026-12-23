package com.prudii.mail.mail.send

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Files
import com.prudii.mail.mail.pop3.Pop3Item
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Outcome
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3Session
import com.prudii.mail.mail.pop3.Pop3State
import com.prudii.mail.mail.pop3.Pop3StateStore
import com.prudii.mail.mail.pop3.Pop3Store
import com.prudii.mail.mail.pop3.Pop3Syncer
import com.prudii.mail.mail.pop3.extractRawPart
import com.prudii.mail.mail.pop3.parseRawMail
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Base64
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val DAY = 24 * 60 * 60 * 1000L
private const val DATE = "Mon, 01 Jan 2024 10:00:00 +0000"

private class ServerMail(var uidl: String, val raw: String)

private class SentStates : Pop3StateStore {
    private val map = HashMap<String, Pop3State>()
    override suspend fun load(accountId: String) = map[accountId] ?: Pop3State()
    override suspend fun save(accountId: String, state: Pop3State) { map[accountId] = state }
    override suspend fun forget(accountId: String) { map.remove(accountId) }
}

@RunWith(RobolectricTestRunner::class)
class Pop3SentBoxTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var pop3: Pop3Store
    private lateinit var syncer: Pop3Syncer
    private lateinit var box: Pop3SentBox
    private val server = mutableListOf<ServerMail>()
    private val now = System.currentTimeMillis()
    @Volatile private var onSql: (String) -> Unit = {}

    private val client = object : Pop3Client {
        override suspend fun list(config: Pop3Config): Pop3Listing = throw UnsupportedOperationException()

        override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> =
            Pop3Outcome.Done(work(Session(server.toList())))
    }

    private class Session(private val msgs: List<ServerMail>) : Pop3Session {
        override val items = msgs.mapIndexed { i, m -> Pop3Item(i + 1, m.uidl) }
        override val loginDelaySeconds: Int? = null
        override suspend fun sizes() = msgs.mapIndexed { i, m -> (i + 1) to m.raw.length.toLong() }.toMap()
        override suspend fun headers(number: Int) = (msgs[number - 1].raw.substringBefore("\r\n\r\n") + "\r\n\r\n").toByteArray()
        override suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean {
            into.write(msgs[number - 1].raw.toByteArray())
            return true
        }
        override suspend fun delete(number: Int) = throw UnsupportedOperationException()
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("pop3-sent.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "pop3-sent.db").allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> onSql(sql) }, { it.run() }).build()
        pop3 = Pop3Store(db, MailStore(db), Pop3Files(tmp.newFolder("pop3")), { now })
        val config = Pop3Config("localhost", 995, MailSecurity.TLS, "user", "secret")
        syncer = Pop3Syncer(client, { config }, SentStates(), pop3, { Pop3Rule() }, db, { _, _ -> }, { now }, {})
        box = Pop3SentBox(pop3, AccountLocks(), { now })
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.POP3, "a", 0, 0)) }
    }

    @After fun tearDown() { db.close() }

    private fun sync() = runBlocking { syncer.sync("a") }
    private fun rows() = runBlocking { db.pop3MailDao().forAccount("a") }
    private fun folder(role: FolderRole) = runBlocking { pop3.folders("a").getValue(role) }
    private fun inFolder(role: FolderRole) = count(folder(role).id)

    private fun count(folderId: Long): List<Unit> =
        db.openHelper.readableDatabase.query("SELECT 1 FROM mails WHERE folderId = $folderId").use { c -> List(c.count) { } }

    private fun raw(id: String, extra: String = "") =
        "Message-ID: <$id@example.test>\r\nDate: $DATE\r\nFrom: me <me@example.test>\r\nTo: to@example.test\r\nSubject: s $id\r\n$extra\r\n\r\nbody $id\r\n"

    private fun mail(text: String, bcc: List<String> = emptyList()) =
        outgoing(tmp.newFile().also { it.writeBytes(text.toByteArray(Charsets.ISO_8859_1)) }, messageId = "<one@example.test>", bcc = bcc)

    @Test fun pop3Copy() {
        val attachment = ByteArray(3000) { (it % 251).toByte() }
        val body = "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nhello\r\n" +
            "--b\r\nContent-Type: application/octet-stream; name=\"f.bin\"\r\nContent-Transfer-Encoding: base64\r\n" +
            "Content-Disposition: attachment; filename=\"f.bin\"\r\n\r\n" + Base64.getMimeEncoder().encodeToString(attachment) + "\r\n--b--\r\n"
        val mail = mail("Message-ID: <one@example.test>\r\nDate: $DATE\r\nFrom: me@example.test\r\nSubject: s\r\n$body", bcc = listOf("hidden@example.test"))
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(false, box.canLook)
        val sent = inFolder(FolderRole.SENT)
        assertEquals(1, sent.size)
        assertTrue(db.openHelper.readableDatabase.query("SELECT read FROM mails WHERE folderId = ${folder(FolderRole.SENT).id}").use { it.moveToFirst() && it.getInt(0) == 1 })
        val row = rows().single()
        assertNull(row.uidl)
        assertTrue(row.quiet)
        // A day and more later, with a fetch in between that finds nothing on the server.
        runBlocking { pop3.files.sweep("a", rows().mapNotNull { it.source }.toSet(), now + 3 * DAY) }
        repeat(3) { assertEquals(SyncResult.Ok(0), sync()) }
        assertEquals(1, rows().size)
        assertEquals(1, inFolder(FolderRole.SENT).size)
        val file = pop3.files.file("a", row.source!!)
        assertTrue(pop3.files.complete("a", row.source!!, row.sha256!!))
        val parsed = parseRawMail(file, "x", now)
        val out = ByteArrayOutputStream()
        assertTrue(extractRawPart(file, parsed.attachments.single().part!!.toInt(), out))
        assertArrayEquals(attachment, out.toByteArray())
        // The copy starts with the hidden recipients, the sent file does not.
        assertTrue(String(file.readBytes(), Charsets.ISO_8859_1).startsWith("Bcc: hidden@example.test\r\nMessage-ID: "))
        assertTrue(!String(mail.source.readBytes(), Charsets.ISO_8859_1).contains("Bcc"))
    }

    @Test fun cancelledWhileSavingKeepsRowAndFileTogether() {
        val mail = mail(raw("one"))
        runBlocking { pop3.folders("a") }
        var cancelled = false
        runBlocking {
            val job = launch(Dispatchers.IO, CoroutineStart.LAZY) { box.file(mail) }
            onSql = { if (it.startsWith("END TRANSACTION")) { cancelled = true; job.cancel() } }
            job.join()
        }
        onSql = {}
        assertTrue(cancelled)
        for (row in rows()) assertTrue(pop3.files.file("a", row.source!!).exists())
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(1, inFolder(FolderRole.SENT).size)
        assertTrue(pop3.files.file("a", rows().single().source!!).exists())
    }

    @Test fun pop3ToMyself() {
        for (i in 1..5) server += ServerMail("u$i", raw("m$i"))
        server += ServerMail("u6", raw("one"))
        assertEquals(Filed.DONE, runBlocking { box.file(mail(raw("one"))) })
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(6, inFolder(FolderRole.INBOX).size)
        assertEquals(1, inFolder(FolderRole.SENT).size)
        // The server numbers everything again.
        server.forEachIndexed { i, m -> m.uidl = "v$i" }
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(6, inFolder(FolderRole.INBOX).size)
        assertEquals(1, inFolder(FolderRole.SENT).size)
        val sentRow = rows().single { it.source!!.startsWith("sent-") }
        assertNull(sentRow.uidl)
        assertEquals(false, sentRow.matched)
        assertEquals(6, rows().count { it.uidl?.startsWith("v") == true })
    }

    @Test fun folderForOlderAccounts() {
        runBlocking { db.folderDao().folders("a") }
        assertEquals(FolderRole.SENT, folder(FolderRole.SENT).role)
    }

    @Test fun deletingTheCopyLeavesNoMarker() {
        assertEquals(Filed.DONE, runBlocking { box.file(mail(raw("one"))) })
        val row = rows().single()
        val actions = com.prudii.mail.mail.pop3.Pop3Actions(db, pop3.files)
        assertEquals(com.prudii.mail.mail.ActionResult.Done, runBlocking { actions.delete("a", com.prudii.mail.mail.RemoteMailRef("SENT", row.source!!.removeSuffix(".eml"), null, 0)) })
        assertTrue(rows().isEmpty())
    }
}
