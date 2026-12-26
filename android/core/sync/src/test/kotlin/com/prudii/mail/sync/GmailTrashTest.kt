package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.mail.imap.GmailScript
import com.prudii.mail.mail.imap.ImapActions
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapConfigLookup
import com.prudii.mail.mail.imap.ImapSyncer
import com.prudii.mail.mail.imap.ScriptedImapServer
import com.prudii.mail.mail.imap.scriptedImapClient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val TRASH = "[Gmail]/Papierkorb"
private const val ALL = "[Gmail]/Alle Nachrichten"
private const val SPAM = "[Gmail]/Spam"

/** Queue, fetch and a scripted Gmail together: "Move to the trash" for a mail that is no longer where the device saw it. */
@RunWith(RobolectricTestRunner::class)
class GmailTrashTest {
    private lateinit var db: AppDatabase
    private lateinit var script: GmailScript
    private lateinit var server: ScriptedImapServer
    private lateinit var syncer: ImapSyncer
    private lateinit var queue: MailActions
    private lateinit var runner: PendingOpRunner
    private var now = System.currentTimeMillis()

    @Before fun setUp() = begin(allMail = true)

    private fun begin(allMail: Boolean) {
        db = openOpDb()
        runBlocking { db.account("a", AccountKind.GMAIL) }
        script = GmailScript()
        script.box("INBOX")
        script.box("News")
        if (allMail) script.box(ALL, "\\HasNoChildren \\All")
        script.box(TRASH, "\\HasNoChildren \\Trash")
        script.box(SPAM, "\\HasNoChildren \\Junk")
        server = ScriptedImapServer(capabilities = script.capabilities, custom = { tag, line -> script.answer(this, tag, line) })
        val configs = ImapConfigLookup { ImapConfig("localhost", server.port, "user", ImapAuth.Password("secret")) }
        val client = scriptedImapClient()
        syncer = ImapSyncer(client, configs, MailStore(db), db, { now }, {})
        queue = MailActions(db, { now }) { _, _ -> }
        val remote = ImapActions(client, configs)
        runner = PendingOpRunner(db, { remote }, RecordedEvents()) { now }
    }

    @After fun tearDown() {
        server.close()
        db.close()
    }

    private suspend fun sync() = assertTrue(syncer.sync("a") is SyncResult.Ok)
    private suspend fun row(path: String, uid: Long = 1) =
        db.mailDao().byRemote(db.folderDao().folders("a").first { it.path == path }.id, "$uid")!!.id

    private suspend fun trash(vararg mails: Long): List<Long> {
        val ids = (queue.trash(mails.toSet()) as QueueResult.Queued).opIds
        now += UNDO_MILLIS
        return ids
    }

    private fun uids(path: String) = script.boxes.getValue(path).mails.size

    private fun arrive(id: String, vararg labels: String) = (labels.toList() + ALL).forEach { script.add(it, id) }

    @Test fun trashedElsewhereIsDone() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val op = trash(row("INBOX")).single()
        script.trashElsewhere("1", TRASH)

        val result = runner.run("a")

        assertEquals(0, result.failed)
        assertEquals(1, result.done)
        assertNull(db.pendingOpDao().byId(op))
        assertEquals(1, uids(TRASH))
    }

    @Test fun aFetchBeforeTheMoveDoesNotFailIt() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val op = trash(row("INBOX")).single()
        script.trashElsewhere("1", TRASH)
        sync()
        assertEquals(OpState.WAITING, db.pendingOpDao().byId(op)!!.state)

        assertEquals(0, runner.run("a").failed)
        assertNull(db.pendingOpDao().byId(op))
    }

    @Test fun lostAnswerAndThenAFetchIsDone() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val op = trash(row("INBOX")).single()
        script.dropAfter = "UID MOVE"
        assertEquals(1, runner.run("a").waiting)
        // The same run goes on with the fetch, which no longer finds the mail in the inbox.
        sync()

        assertEquals(0, runner.run("a").failed)
        assertNull(db.pendingOpDao().byId(op))
        assertEquals(1, uids(TRASH))
    }

    @Test fun twoLabelsOfOneMailAreTrashedOnce() = runBlocking {
        arrive("1", "INBOX", "News")
        sync()
        trash(row("INBOX"), row("News"))

        val result = runner.run("a")

        assertEquals(0, result.failed)
        assertEquals(2, result.done)
        assertEquals(1, uids(TRASH))
    }

    @Test fun deletedForGoodElsewhereIsDone() = runBlocking {
        arrive("1", "INBOX")
        sync()
        trash(row("INBOX"))
        script.boxes.values.forEach { it.mails.clear() }

        assertEquals(0, runner.run("a").failed)
        assertEquals(0, db.pendingOpDao().waitingCount("a"))
    }

    @Test fun archivedElsewhereStillGoesToTheTrash() = runBlocking {
        arrive("1", "INBOX")
        arrive("2", "INBOX")
        sync()
        trash(row("INBOX"))
        script.boxes.getValue("INBOX").mails.remove(1L)

        assertEquals(1, runner.run("a").done)

        assertEquals(listOf("1"), script.boxes.getValue(TRASH).mails.values.map { it.gmailId })
        // The other mail is untouched.
        assertEquals(listOf("2"), script.boxes.getValue(ALL).mails.values.map { it.gmailId })
        assertEquals(listOf("2"), script.boxes.getValue("INBOX").mails.values.map { it.gmailId })
    }

    @Test fun inSpamStaysVisible() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val op = trash(row("INBOX")).single()
        script.boxes.values.forEach { it.mails.clear() }
        script.add(SPAM, "1")

        assertEquals(1, runner.run("a").failed)
        assertEquals(OpReason.NOT_FOUND, db.pendingOpDao().byId(op)!!.reason)
        assertEquals(1, uids(SPAM))
    }

    @Test fun withoutAllMailNothingIsAssumed() = runBlocking {
        tearDown()
        begin(allMail = false)
        script.add("INBOX", "1")
        sync()
        val op = trash(row("INBOX")).single()
        script.boxes.getValue("INBOX").mails.clear()

        assertEquals(1, runner.run("a").failed)
        assertEquals(OpState.FAILED, db.pendingOpDao().byId(op)!!.state)
    }

    /** The note that an older version left behind: the row has no number any more. */
    @Test fun tryAgainSettlesAnOldFailure() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val mail = row("INBOX")
        val op = trash(mail).single()
        script.trashElsewhere("1", TRASH)
        db.mailDao().detach(mail)
        db.pendingOpDao().fail(op, OpReason.NOT_FOUND)

        queue.retry(op)

        assertEquals(0, runner.run("a").failed)
        assertNull(db.pendingOpDao().byId(op))
        assertNull(db.mailDao().byId(mail))
    }

    @Test fun discardChangesNothingOnTheServer() = runBlocking {
        arrive("1", "INBOX")
        sync()
        val op = trash(row("INBOX")).single()
        db.pendingOpDao().fail(op, OpReason.NOT_FOUND)
        val sent = server.commands.size

        queue.discard(op)

        assertEquals(0, runner.run("a").done)
        assertEquals(sent, server.commands.size)
        assertEquals(1, uids("INBOX"))
    }
}
