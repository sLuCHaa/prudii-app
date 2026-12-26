package com.prudii.mail.data

import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.openTestDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailStoreTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore

    @Before fun setUp() { db = openTestDb("store.db"); store = MailStore(db) }
    @After fun tearDown() { db.close() }

    private suspend fun ids(folderId: Long) = db.mailDao().detached(folderId).map { it.id } + db.mailDao().inRange(folderId, 0, Long.MAX_VALUE).map { it.id }

    @Test fun pageIsAllOrNothing() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val failing = object : AbstractList<NewMail>() {
            override val size = 100
            override fun get(index: Int): NewMail = if (index == 49) error("broken") else newMail(index + 1L)
        }
        val before = folder.copy(syncedUpTo = null)
        val cursors = folder.copy(syncedUpTo = 77)
        try { store.putPage(cursors, failing) } catch (e: IllegalStateException) { /* expected */ }
        assertEquals(0, db.accountDao().mailCount("a"))
        assertNull(db.folderDao().folder(before.id)!!.syncedUpTo)
    }

    @Test fun pageTwiceIsHarmless() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val page = (1L..5L).map { newMail(it) }
        assertEquals(5, store.putPage(folder.copy(syncedUpTo = 5), page).size)
        assertEquals(5, db.accountDao().mailCount("a"))
        assertTrue(store.putPage(folder.copy(syncedUpTo = 5), page).isEmpty())
        assertEquals(5, db.accountDao().mailCount("a"))
        assertEquals(5L, db.folderDao().folder(folder.id)!!.syncedUpTo)
    }

    @Test fun reconcileOnlyInRange() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putPage(folder, listOf(newMail(5), newMail(12), newMail(15)))
        store.reconcile(folder.id, 10, 20, mapOf(15L to MailFlags(true, false)))
        val left = db.mailDao().inRange(folder.id, 0, 100).associateBy { it.remoteId }
        assertEquals(setOf("5", "15"), left.keys)
        assertTrue(left.getValue("15").read)
    }

    @Test fun reloadKeepsIdsByMessageId() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val id = store.putPage(folder, listOf(newMail(1, at = 100, messageId = "x"))).single()
        db.accountDao().insertOp(op("a", id, OpType.READ, true))
        store.startReload(folder.id, 9)
        assertNull(db.mailDao().detached(folder.id).single().remoteId)
        assertTrue(store.putPage(folder, listOf(newMail(40, at = 100, messageId = "x"))).isEmpty())
        val row = db.mailDao().inRange(folder.id, 0, 100).single()
        assertEquals(id, row.id)
        assertEquals("40", row.remoteId)
        assertEquals(1, db.pendingOpDao().countForMail(id))
    }

    @Test fun changedMarksAndMissingMailsLikeReconcile() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val ids = store.putPage(folder, (1L..4L).map { newMail(it) })
        db.accountDao().insertOp(op("a", ids[1], OpType.READ, true))
        store.applyFlags(folder.id, mapOf(1L to MailFlags(read = true, starred = false), 2L to null, 3L to null))
        assertTrue(db.mailDao().byRemote(folder.id, "1")!!.read)
        // marked deleted: the one with a waiting action is detached, the other goes
        assertNull(db.mailDao().byRemote(folder.id, "2"))
        assertNull(db.mailDao().byRemote(folder.id, "3"))
        assertEquals(listOf(ids[1]), db.mailDao().detached(folder.id).map { it.id })
        store.removeMissing(folder.id, 1, 4, setOf(1L))
        assertEquals(listOf(1L), db.mailDao().inRange(folder.id, 0, 100).map { it.remoteId!!.toLong() })
    }

    @Test fun reloadForgetsTheChangeNumber() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        db.folderDao().updateCursorsWithModSeq(folder.id, 1, 5, 0, 6, 5, 1, 1, 77, 88)
        assertEquals(77L, db.folderDao().folder(folder.id)!!.highestModSeq)
        // a normal save keeps the number it is given
        store.putPage(db.folderDao().folder(folder.id)!!, listOf(newMail(1)))
        assertEquals(88L, db.folderDao().folder(folder.id)!!.flagsFullAt)
        store.startReload(folder.id, 9)
        val after = db.folderDao().folder(folder.id)!!
        assertNull(after.highestModSeq)
        assertNull(after.flagsFullAt)
    }

    @Test fun reloadDoesNotGuess() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val first = store.putPage(folder, listOf(newMail(1, at = 100, messageId = "x"), newMail(2, at = 200, messageId = "x"))).sorted()
        store.startReload(folder.id, 9)
        // same Message-ID, but a time that fits neither row
        val fresh = store.putPage(folder, listOf(newMail(3, at = 300, messageId = "x"), newMail(4, at = 400, messageId = null)))
        assertEquals(2, fresh.size)
        assertTrue(fresh.none { it in first })
        // fits exactly one row
        assertTrue(store.putPage(folder, listOf(newMail(5, at = 200, messageId = "x"))).isEmpty())
        assertEquals(first[1], db.mailDao().byRemote(folder.id, "5")!!.id)
        // without a Message-ID there is never a match
        store.finishReload(folder.id)
        assertEquals(setOf("3", "4", "5"), db.mailDao().inRange(folder.id, 0, 100).map { it.remoteId }.toSet())
        assertEquals(3, db.accountDao().mailCount("a"))
    }

    @Test fun reconcileKeepsNonNumericIds() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val id = store.putPage(folder, listOf(newMail(1).copy(remoteId = "abc"), newMail(12))).first()
        store.reconcile(folder.id, 0, 20, mapOf(12L to MailFlags(false, false)))
        assertEquals(setOf("abc", "12"), db.mailDao().byRemote(folder.id, "abc")?.let { setOf(it.remoteId!!, "12") })
        assertEquals(id, db.mailDao().byRemote(folder.id, "abc")!!.id)
    }

    @Test fun finishReloadSettlesOpsByType() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val ids = store.putPage(folder, (1L..5L).map { newMail(it) } + newMail(6, messageId = null))
        db.accountDao().insertOp(op("a", ids[0], OpType.MOVE))
        db.accountDao().insertOp(op("a", ids[5], OpType.MOVE))
        db.accountDao().insertOp(op("a", ids[1], OpType.READ, true))
        db.accountDao().insertOp(op("a", ids[2], OpType.DELETE))
        db.accountDao().insertOp(op("a", ids[3], OpType.MOVE, state = OpState.FAILED).copy(reason = OpReason.REFUSED))
        store.startReload(folder.id, 9)
        store.finishReload(folder.id)
        // MOVE: the queue looks for the mail, or it fails if nothing identifies it. READ and DELETE: moot or reached, the
        // action goes. No action: the row goes.
        assertEquals(setOf(ids[0], ids[3], ids[5]), db.mailDao().detached(folder.id).map { it.id }.toSet())
        assertEquals(0, db.pendingOpDao().countForMail(ids[1]))
        assertEquals(0, db.pendingOpDao().countForMail(ids[2]))
        val failed = MailRepository(db).failedOps().first().associateBy { it.subject }
        assertEquals(OpState.WAITING, db.pendingOpDao().forMail(ids[0]).single().state)
        assertEquals(OpReason.NOT_FOUND, failed.getValue("subject 6").reason)
        assertEquals(OpReason.REFUSED, failed.getValue("subject 4").reason)
        assertEquals(2, failed.size)
    }

    @Test fun accountDeletedMeanwhile() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        db.accountDao().deleteAccount("a")
        assertTrue(store.putPage(folder, listOf(newMail(1))).isEmpty())
        assertEquals(0, db.accountDao().mailCount("a"))
        assertTrue(store.putFolders("a", listOf(RemoteFolder("INBOX", "INBOX", com.prudii.mail.data.db.FolderRole.INBOX, true))).isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
class MailStoreFailOpsTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore

    @Before fun setUp() { db = openTestDb("failops.db"); store = MailStore(db) }
    @After fun tearDown() { db.close() }

    @Test fun failsOnlyWaitingOps() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        store.putPage(folder, listOf(newMail(1)))
        val mailId = db.mailDao().byRemote(folder.id, "1")!!.id
        db.accountDao().insertOp(op("a", mailId, OpType.READ, true))
        val refused = db.accountDao().insertOp(op("a", mailId, OpType.STAR, true, OpState.FAILED).copy(reason = OpReason.REFUSED))
        store.failOps(mailId)
        val byType = db.pendingOpDao().forMail(mailId).associateBy { it.type }
        assertEquals(OpReason.NOT_FOUND, byType.getValue(OpType.READ).reason)
        assertEquals(OpState.FAILED, byType.getValue(OpType.READ).state)
        assertEquals(OpReason.REFUSED, byType.getValue(OpType.STAR).reason)
        assertTrue(refused > 0)
    }
}
