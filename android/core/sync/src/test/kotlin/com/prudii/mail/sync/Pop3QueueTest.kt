package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.pop3.Pop3Actions
import com.prudii.mail.mail.pop3.Pop3Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The POP3 actions behind the real queue: no server anywhere, undo as for every account. */
@RunWith(RobolectricTestRunner::class)
class Pop3QueueTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var files: Pop3Files
    private var now = 1_000_000L
    private var inbox = 0L
    private var archive = 0L
    private var trash = 0L
    private lateinit var runner: PendingOpRunner
    private lateinit var queue: MailActions

    @Before fun setUp() = runBlocking {
        db = openOpDb()
        files = Pop3Files(tmp.newFolder("pop3"))
        db.account("a", AccountKind.POP3)
        inbox = db.folder("a", "INBOX", FolderRole.INBOX)
        archive = db.folder("a", "ARCHIVE", FolderRole.ARCHIVE)
        trash = db.folder("a", "TRASH", FolderRole.TRASH)
        runner = PendingOpRunner(db, { if (it == AccountKind.POP3) Pop3Actions(db, files) else null }, RecordedEvents()) { now }
        queue = MailActions(db, { now }) { _, _ -> }
    }

    @After fun tearDown() { db.close() }

    private suspend fun folderOf(mail: Long) = db.mailDao().byId(mail)!!.folderId

    @Test fun undoThenMoveThenDeleteForever() = runBlocking {
        val stored = files.write("a", "m1.eml") { it.write("Subject: s\r\n\r\nb".toByteArray()) }
        val mail = db.mail("a", inbox, "m1")
        db.pop3MailDao().insert(
            Pop3MailEntity(
                accountId = "a", uidl = "u1", mailId = mail, messageId = "<m1>", date = 1, source = stored.name, sha256 = stored.sha256,
                state = Pop3State.STORED, quiet = false, matched = false, fetchedAt = 1,
            ),
        )

        // Undone in time: nothing was sent, the mail never left the inbox.
        val ids = (queue.archive(setOf(mail)) as QueueResult.Queued).opIds
        now += UNDO_MILLIS - 1
        assertEquals(0, runner.run("a").done)
        assertEquals(Undone(1, 0), queue.undo(ids))
        assertEquals(inbox, folderOf(mail))

        // Not undone: the mail lands in the archive under the same id.
        queue.archive(setOf(mail))
        now += UNDO_MILLIS
        assertEquals(1, runner.run("a").done)
        assertEquals(archive, folderOf(mail))
        assertEquals("m1", db.mailDao().byId(mail)!!.remoteId)

        queue.trash(setOf(mail))
        now += UNDO_MILLIS
        runner.run("a")
        assertEquals(trash, folderOf(mail))

        queue.deleteForever(setOf(mail))
        now += UNDO_MILLIS
        assertEquals(1, runner.run("a").done)
        assertNull(db.mailDao().byId(mail))
        val marker = db.pop3MailDao().forAccount("a").single()
        assertEquals(Pop3State.DELETED, marker.state)
        assertEquals(stored.sha256, marker.sha256)
        assertTrue(!files.file("a", stored.name).exists())
    }
}
