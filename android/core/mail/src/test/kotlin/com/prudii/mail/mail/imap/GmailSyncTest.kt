package com.prudii.mail.mail.imap

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val ALL = "[Gmail]/All Mail"
private const val STARRED = "[Gmail]/Starred"
private const val IMPORTANT = "[Gmail]/Important"

/** Gmail through the real client and a scripted server; the copies in the labels count once. */
@RunWith(RobolectricTestRunner::class)
class GmailSyncTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private lateinit var db: AppDatabase
    private lateinit var script: GmailScript
    private lateinit var server: ScriptedImapServer
    private lateinit var store: MailStore
    private lateinit var syncer: ImapSyncer
    private val steps = mutableListOf<FolderStep>()

    @After fun tearDown() {
        closeables.forEach { it.close() }
        db.close()
    }

    private fun begin(gmail: Boolean = true) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("gmail.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "gmail.db").allowMainThreadQueries().build()
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.IMAP, "a", 0, 0)) }
        script = GmailScript(gmail)
        script.box("[Gmail]", "\\HasChildren", selectable = false)
        script.box("INBOX")
        script.box(ALL, "\\HasNoChildren \\All")
        script.box(STARRED, "\\HasNoChildren \\Flagged")
        script.box(IMPORTANT, "\\HasNoChildren \\Important")
        server = ScriptedImapServer(capabilities = script.capabilities, custom = { tag, line -> script.answer(this, tag, line) })
        closeables += server
        val config = ImapConfig("localhost", server.port, "user", ImapAuth.Password("secret"))
        val client = AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }
        store = MailStore(db)
        syncer = ImapSyncer(client, ImapConfigLookup { config }, store, db, { System.currentTimeMillis() }, {}, { steps += it })
    }

    private fun sync() = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }
    private fun folderId(path: String) = runBlocking { db.folderDao().folders("a").first { it.path == path }.id }
    private fun syncFolder(path: String) = runBlocking { syncer.syncFolder("a", folderId(path)) }
    private fun row(path: String, uid: Long) = runBlocking { db.mailDao().byRemote(folderId(path), uid.toString())!! }
    private fun examined() = server.commands.filter { " EXAMINE " in it }
    private fun unread(role: FolderRole) = runBlocking { db.folderDao().rows(0).first().first { it.role == role }.unread }

    @Test fun twoLabelsCountOnce() {
        begin()
        assertEquals(SyncResult.Ok(0), sync())
        // The user has opened All Mail before, so its new mails arrive by the same way as the inbox's.
        assertEquals(SyncResult.Ok(0), syncFolder(ALL))
        script.add("INBOX", "100")
        script.add(ALL, "100")
        assertEquals(SyncResult.Ok(1), sync())
        assertEquals(SyncResult.Ok(0), syncFolder(ALL))
        assertEquals(SyncResult.Ok(0), sync())
        // The folder counters show it once as well: in the inbox, not again in the copy.
        assertEquals(1, unread(FolderRole.INBOX))
        assertEquals(0, unread(FolderRole.ALL))
    }

    @Test fun copiesGetNoStepOnTheFirstFetch() {
        begin()
        script.add("INBOX", "1")
        script.add(ALL, "1")
        sync()
        val copies = runBlocking { db.folderDao().folders("a").filter { it.role in setOf(FolderRole.ALL, FolderRole.STARRED, FolderRole.IMPORTANT) }.map { it.id } }
        assertEquals(3, copies.size)
        assertTrue(steps.isNotEmpty())
        assertTrue(steps.none { it.folderId in copies })
    }

    @Test fun archivedMailCountsInAllMail() {
        begin()
        script.add(ALL, "7")
        sync()
        syncFolder(ALL)
        assertEquals(1, unread(FolderRole.ALL))
    }

    @Test fun virtualFoldersOnlyWhenOpened() {
        begin()
        script.add("INBOX", "1")
        script.add(ALL, "1")
        script.add(STARRED, "1")
        script.add(IMPORTANT, "1")
        sync()
        assertEquals(1, examined().size)
        assertTrue(examined()[0], "INBOX" in examined()[0])
        syncFolder(ALL)
        syncFolder(STARRED)
        syncFolder(IMPORTANT)
        assertEquals(4, examined().size)
        assertTrue(examined()[1], "All Mail" in examined()[1])
        assertTrue(examined()[2], "Starred" in examined()[2])
        assertTrue(examined()[3], "Important" in examined()[3])
    }

    @Test fun gmailIdIsStored() {
        begin()
        // Larger than 2^63: a signed number would turn it into something else, or into -1 for every mail.
        script.add("INBOX", "13835058055282163712")
        script.add(ALL, "13835058055282163712")
        script.add(ALL, "18446744073709551615")
        sync()
        syncFolder(ALL)
        assertEquals("13835058055282163712", row("INBOX", 1).gmailId)
        assertEquals("13835058055282163712", row(ALL, 1).gmailId)
        assertEquals("18446744073709551615", row(ALL, 2).gmailId)
        assertTrue(server.commands.any { "X-GM-MSGID" in it })
    }

    @Test fun readSpreadsToCopies() {
        begin()
        script.add("INBOX", "5")
        script.add("INBOX", "6")
        script.add(ALL, "5")
        script.add(ALL, "6")
        sync()
        syncFolder(ALL)
        assertFalse(row(ALL, 1).read)
        script.setRead("5", true)
        // Only the inbox is fetched again; the copy in All Mail follows without being opened.
        sync()
        assertTrue(row("INBOX", 1).read)
        assertTrue(row(ALL, 1).read)
        assertFalse(row(ALL, 2).read)
        assertTrue(examined().drop(2).toString(), examined().drop(2).all { "INBOX" in it })
    }

    @Test fun imapServerWithoutExtension() {
        begin(gmail = false)
        script.add("INBOX", "1")
        sync()
        assertTrue(server.commands.any { "UID FETCH" in it })
        assertTrue(server.commands.toString(), server.commands.none { "X-GM-MSGID" in it })
        assertNull(row("INBOX", 1).gmailId)
    }
}
