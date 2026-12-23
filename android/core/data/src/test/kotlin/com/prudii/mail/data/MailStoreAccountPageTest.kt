package com.prudii.mail.data

import android.database.sqlite.SQLiteFullException
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.folder
import com.prudii.mail.data.db.openTestDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailStoreAccountPageTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore

    @Before fun setUp() { db = openTestDb("accountpage.db"); store = MailStore(db) }
    @After fun tearDown() { db.close() }

    private fun remote(id: String, read: Boolean = false) = newMail(1, read = read).copy(remoteId = id)

    @Test fun putAccountPageMovesRow() = runBlocking {
        db.account("a")
        val one = store.folder(db, "a", "one")
        val two = store.folder(db, "a", "two", FolderRole.ARCHIVE)
        store.putAccountPage(one, listOf(remote("A")), 10)
        val id = db.mailDao().byRemote(one.id, "A")!!.id
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        val created = store.putAccountPage(two, listOf(remote("A")), 20)
        assertTrue(created.isEmpty())
        assertEquals(1, db.accountDao().mailCount("a"))
        val row = db.mailDao().byId(id)!!
        assertEquals(two.id, row.folderId)
        assertEquals(20L, row.seenAt)
        assertEquals(1, db.pendingOpDao().countForMail(id))
    }

    @Test fun flagOnlyDeltaItemKeepsTheContent() = runBlocking {
        db.account("a")
        val one = store.folder(db, "a", "one")
        val full = remote("A").copy(subject = "kept subject", fromAddress = "f@example.test", text = "kept text")
        store.putAccountPage(one, listOf(full.copy(flags = MailFlags(false, true))), 1)
        val id = db.mailDao().byRemote(one.id, "A")!!.id
        // Only the id and the read flag came.
        val flagOnly = NewMail("A", null, null, "", "", "", "", 0, MailFlags(true, false), emptyList(), "", null, partial = true, hasStar = false)
        val created = store.putAccountPage(one, listOf(flagOnly, flagOnly.copy(remoteId = "unknown")), 2)
        assertTrue(created.isEmpty())
        val row = db.mailDao().byId(id)!!
        assertEquals("kept subject", row.subject)
        assertEquals("f@example.test", row.fromAddress)
        assertEquals(full.receivedAt, row.receivedAt)
        assertEquals("kept text", db.mailDao().bodyOf(id)!!.text)
        assertTrue(row.read)
        assertTrue(row.starred)
        assertEquals(1, db.accountDao().mailCount("a"))
    }

    @Test fun moveMailMeetsTwin() = runBlocking {
        db.account("a")
        val one = store.folder(db, "a", "one")
        val two = store.folder(db, "a", "two", FolderRole.ARCHIVE)
        store.putAccountPage(one, listOf(remote("A")), 1)
        // A sync stored the mail in the target already, under the same id.
        store.putPage(two, listOf(remote("A")))
        val id = db.mailDao().byRemote(one.id, "A")!!.id
        val twin = db.mailDao().byRemote(two.id, "A")!!.id
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        store.moveMail(id, two.id, "A")
        assertEquals(1, db.accountDao().mailCount("a"))
        assertEquals(two.id, db.mailDao().byId(id)!!.folderId)
        assertEquals(null, db.mailDao().byId(twin))
        assertEquals(1, db.pendingOpDao().countForMail(id))
    }

    @Test fun putAccountPageIsCaseSensitive() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val created = store.putAccountPage(folder, listOf(remote("Ab"), remote("aB")), 1)
        assertEquals(2, created.size)
        assertEquals(2, db.accountDao().mailCount("a"))
    }

    @Test fun putAccountPageKeepsWaitingFlags() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putAccountPage(folder, listOf(remote("A", read = false)), 1)
        val id = db.mailDao().byRemote(folder.id, "A")!!.id
        // The user marked it read; the server still says unread, then says read=false while the action waits.
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        store.putAccountPage(folder, listOf(remote("A", read = false)), 2)
        assertTrue(db.mailDao().folderList(folder.id, 0).all().single().read)
        // The server value differs from the waiting one in the other direction too.
        db.pendingOpDao().deleteForMail(id)
        db.accountDao().insertOp(op("a", id, OpType.READ, false))
        store.putAccountPage(folder, listOf(remote("A", read = true)), 3)
        assertTrue(!db.mailDao().folderList(folder.id, 0).all().single().read)
    }

    @Test fun announcedMailsAreCountedOnce() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putAccountPage(folder, listOf(remote("A"), remote("B", read = true)), 1, announce = true)
        store.putAccountPage(folder, listOf(remote("C")), 2, announce = false)
        assertEquals(1, store.takeUnannounced(folder.id))
        assertEquals(0, store.takeUnannounced(folder.id))
    }

    @Test fun movedRowIsNoLongerUnannounced() = runBlocking {
        db.account("a")
        val one = store.folder(db, "a", "one")
        val two = store.folder(db, "a", "two", FolderRole.ARCHIVE)
        store.putAccountPage(one, listOf(remote("A")), 1, announce = true)
        store.moveMail(db.mailDao().byRemote(one.id, "A")!!.id, two.id, "A")
        store.moveMail(db.mailDao().byRemote(two.id, "A")!!.id, one.id, "A")
        assertEquals(0, store.takeUnannounced(one.id))
    }

    @Test fun knownRowTakesNewContentButKeepsWaitingFlags() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putAccountPage(folder, listOf(remote("A")), 1)
        val id = db.mailDao().byRemote(folder.id, "A")!!.id
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        store.putAccountPage(folder, listOf(remote("A").copy(subject = "new subject", text = "new text", html = "<p>x</p>")), 2)
        val row = db.mailDao().byId(id)!!
        assertEquals("new subject", row.subject)
        assertEquals("new text", row.preview)
        assertEquals("new text", db.mailDao().bodyOf(id)!!.text)
        assertEquals("<p>x</p>", db.mailDao().bodyOf(id)!!.html)
        assertTrue(db.mailDao().folderList(folder.id, 0).all().single().read)
    }

    @Test fun linkAndPageTogether() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putAccountPage(folder.copy(syncLink = "old"), emptyList(), 1)
        val failing = object : AbstractList<NewMail>() {
            override val size = 5
            override fun get(index: Int): NewMail = if (index == 3) throw SQLiteFullException() else remote("id$index")
        }
        try {
            store.putAccountPage(folder.copy(syncLink = "new", syncedUpTo = 1), failing, 2)
        } catch (e: SQLiteFullException) { /* expected */ }
        assertEquals("old", db.folderDao().folder(folder.id)!!.syncLink)
        assertEquals(0, db.accountDao().mailCount("a"))
    }

    @Test fun folderToStringHidesLink() {
        val text = folder("a", "INBOX").copy(syncLink = "https://link.example.test/secret").toString()
        assertTrue("secret" !in text && "INBOX" !in text && text.endsWith("(redacted)"))
    }

    @Test fun emptyFolderListChangesNothing() = runBlocking {
        db.account("a")
        store.folder(db, "a")
        store.putFolders("a", emptyList())
        assertEquals(1, db.accountDao().folderCount("a"))
    }
}
