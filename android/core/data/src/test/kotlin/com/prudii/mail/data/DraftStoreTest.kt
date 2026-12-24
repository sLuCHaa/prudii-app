package com.prudii.mail.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.FileState
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DraftStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "draft-store.db"
    private lateinit var db: AppDatabase
    private lateinit var root: File
    private lateinit var store: DraftStore
    private var now = 1_000_000_000L

    private fun open(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, dbName).allowMainThreadQueries().build()

    @Before fun setUp() = runBlocking {
        context.deleteDatabase(dbName)
        root = File(context.cacheDir, "drafts-test-${System.nanoTime()}")
        db = open()
        db.account("a")
        store = DraftStore(db, root) { now }
    }

    @After fun tearDown() { db.close(); root.deleteRecursively() }

    private fun draft(text: String = "hello") = DraftEntity(
        accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
        to = listOf(Recipient("x@example.test", "Ex Ample")), cc = emptyList(), bcc = emptyList(), subject = "Subject", text = text,
        quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
    )

    private suspend fun put(id: Long, name: String, size: Int) = store.addFile(id, name, "application/pdf") { it.write(ByteArray(size) { 1 }) }
    private fun filesOf(id: Long) = File(root, id.toString()).listFiles().orEmpty().toList()
    private suspend fun queue(id: Long) {
        db.outboxDao().insert(
            OutboxEntity(accountId = "a", draftId = id, messageId = "m$id@example.test", source = "s", state = OutboxState.QUEUED, owner = null,
                handedOver = false, attempts = 0, checks = 0, notBefore = 0, reason = null, remoteId = null, remoteReady = false, filed = false,
                queuedAt = 0, changedAt = 0),
        )
    }

    @Test fun survivesRestart() = runBlocking {
        val id = store.create(draft("body text"))
        val added = put(id, "a.pdf", 10) as AddResult.Added
        db.close()
        db = open()
        store = DraftStore(db, root) { now }
        val got = store.draft(id).first()!!
        assertEquals("body text", got.draft.text)
        assertEquals("Subject", got.draft.subject)
        assertEquals(listOf(Recipient("x@example.test", "Ex Ample")), got.draft.to)
        assertEquals(1, got.files.size)
        assertEquals(added.fileId, got.files[0].id)
        assertEquals("a.pdf", got.files[0].name)
        assertEquals(10L, got.files[0].bytes)
        assertEquals(10L, File(root, "$id/${got.files[0].file}").length())
    }

    @Test fun limit() = runBlocking {
        val id = store.create(draft())
        assertTrue(put(id, "big.bin", 24 * 1024 * 1024) is AddResult.Added)
        assertEquals(AddResult.TooLarge, put(id, "more.bin", 2 * 1024 * 1024))
        assertEquals(1, db.draftDao().files(id).size)
        assertEquals(1, filesOf(id).size)
        // A source that never ends stops at the limit.
        var written = 0L
        val other = store.create(draft())
        val result = store.addFile(other, "endless", "application/octet-stream") { out ->
            val chunk = ByteArray(8192)
            while (true) { out.write(chunk); written += chunk.size }
        }
        assertEquals(AddResult.TooLarge, result)
        assertTrue(written <= MAX_FILES_BYTES + 8192)
        assertEquals(0, db.draftDao().files(other).size)
        assertEquals(0, filesOf(other).size)
    }

    @Test fun diskFull() = runBlocking {
        val id = store.create(draft("keep"))
        val before = store.draft(id).first()
        val result = store.addFile(id, "a.pdf", "application/pdf") { it.write(ByteArray(100)); throw IOException("No space left on device") }
        assertEquals(AddResult.NoSpace, result)
        assertEquals(0, filesOf(id).size)
        assertEquals(before, store.draft(id).first())
    }

    @Test fun unreadableSource() = runBlocking {
        val id = store.create(draft())
        assertEquals(AddResult.Unreadable, store.addFile(id, "a", "x/y") { throw IOException("gone") })
        assertEquals(0, filesOf(id).size)
    }

    @Test fun queuedIsReadOnly() = runBlocking {
        val id = store.create(draft("one"))
        val file = (put(id, "a.pdf", 5) as AddResult.Added).fileId
        queue(id)
        val stored = store.draft(id).first()!!.draft
        assertFalse(store.save(stored.copy(text = "two")))
        store.removeFile(file)
        assertFalse(store.discard(id))
        assertFalse(store.setFile(db.draftDao().file(file)!!.copy(name = "b.pdf")))
        assertEquals(AddResult.Unreadable, put(id, "c.pdf", 5))
        val got = store.draft(id).first()!!
        assertEquals("one", got.draft.text)
        assertEquals(1, got.files.size)
        assertEquals("a.pdf", got.files[0].name)
        assertEquals(1, filesOf(id).size)
        assertTrue(store.openDrafts().first().isEmpty())
    }

    @Test fun discardCleans() = runBlocking {
        val one = store.create(draft())
        val two = store.create(draft())
        put(one, "a", 3); put(two, "b", 3)
        assertTrue(store.discard(one))
        assertNull(store.draft(one).first())
        assertEquals(0, db.draftDao().files(one).size)
        assertFalse(File(root, one.toString()).exists())
        assertEquals(1, db.draftDao().files(two).size)
        assertEquals(1, filesOf(two).size)
    }

    @Test fun pendingFiles() = runBlocking {
        val id = store.create(draft())
        val pending = DraftFileEntity(draftId = id, name = "p.pdf", mime = "application/pdf", bytes = 0, file = null, originalFile = null, originalBytes = null,
            useOriginal = false, locationRemoved = false, contentId = null, state = FileState.LOADING, source = null)
        val ids = store.addPending(id, listOf(pending, pending.copy(name = "q.pdf")))
        assertEquals(2, ids.size)
        db.close()
        db = open()
        store = DraftStore(db, root) { now }
        assertEquals(listOf(FileState.LOADING, FileState.LOADING), store.draft(id).first()!!.files.map { it.state })
        assertTrue(store.fillFile(ids[0]) { it.write(ByteArray(7)) } is AddResult.Added)
        val ok = db.draftDao().file(ids[0])!!
        assertEquals(FileState.READY, ok.state)
        assertEquals(7L, ok.bytes)
        assertEquals(7L, File(root, "$id/${ok.file}").length())
        assertEquals(AddResult.Unreadable, store.fillFile(ids[1]) { throw IOException("x") })
        assertEquals(FileState.FAILED, db.draftDao().file(ids[1])!!.state)
        assertNotNull(store.draft(id).first())
        assertEquals(1, filesOf(id).size)
    }

    private suspend fun pendingRow(id: Long): Long = store.addPending(
        id,
        listOf(DraftFileEntity(draftId = id, name = "p", mime = "x/y", bytes = 0, file = null, originalFile = null, originalBytes = null,
            useOriginal = false, locationRemoved = false, contentId = null, state = FileState.LOADING, source = null)),
    ).single()

    private fun loadingRow(source: com.prudii.mail.data.db.AttachmentInfo?, state: FileState = FileState.LOADING) = DraftFileEntity(
        draftId = 0, name = "p", mime = "x/y", bytes = 0, file = null, originalFile = null, originalBytes = null,
        useOriginal = false, locationRemoved = false, contentId = null, state = state, source = source,
    )

    @Test fun orphanedLoadingRowsFailAtStart() = runBlocking {
        val id = store.create(draft())
        val shared = pendingRow(id)
        val fromMail = store.addPending(id, listOf(loadingRow(com.prudii.mail.data.db.AttachmentInfo("a.pdf", 5)))).single()
        val ready = store.addPending(id, listOf(loadingRow(null))).single()
        assertTrue(store.fillFile(ready) { it.write(ByteArray(3)) } is AddResult.Added)
        assertEquals(1, store.failOrphans())
        assertEquals(FileState.FAILED, db.draftDao().file(shared)!!.state)
        // What can be loaded again from the mail keeps loading; a finished file stays.
        assertEquals(FileState.LOADING, db.draftDao().file(fromMail)!!.state)
        assertEquals(FileState.READY, db.draftDao().file(ready)!!.state)
        assertEquals(0, store.failOrphans())
    }

    @Test fun draftAndItsLoadingRowsComeTogether() = runBlocking {
        val info = com.prudii.mail.data.db.AttachmentInfo("a.pdf", 5)
        val id = store.createWithPending(draft(), listOf({ d -> loadingRow(info).copy(draftId = d) }, { d -> loadingRow(info).copy(draftId = d, name = "b.pdf") }))
        assertEquals(2, db.draftDao().files(id).size)
        assertTrue(db.draftDao().files(id).all { it.state == FileState.LOADING && it.source == info && it.draftId == id })
        assertTrue(File(root, id.toString()).isDirectory)
    }

    @Test fun fillFileChecksLimitAtTheEnd() = runBlocking {
        val id = store.create(draft())
        val row = pendingRow(id)
        // Another file arrives while this one is being loaded.
        val result = store.fillFile(row) { out ->
            assertTrue(put(id, "other", 20 * 1024 * 1024) is AddResult.Added)
            out.write(ByteArray(10 * 1024 * 1024))
        }
        assertEquals(AddResult.TooLarge, result)
        assertEquals(FileState.FAILED, db.draftDao().file(row)!!.state)
        assertNull(db.draftDao().file(row)!!.file)
        assertEquals(1, filesOf(id).size)
    }

    @Test fun fillFileFailureOnQueuedDraftChangesNothing() = runBlocking {
        val id = store.create(draft())
        val row = pendingRow(id)
        val result = store.fillFile(row) { queue(id); throw IOException("gone") }
        assertEquals(AddResult.Unreadable, result)
        assertEquals(FileState.LOADING, db.draftDao().file(row)!!.state)
        assertEquals(0, filesOf(id).size)
    }

    @Test fun strangeName() = runBlocking {
        val id = store.create(draft())
        put(id, "../../a/b.pdf", 4)
        val row = db.draftDao().files(id).single()
        assertEquals("../../a/b.pdf", row.name)
        val fname = row.file!!
        assertFalse(fname.contains("/") || fname.contains(".."))
        assertEquals(1, filesOf(id).size)
        assertEquals(setOf(id.toString()), root.list()!!.toSet())
    }

    @Test fun originalTravelsAlong() = runBlocking {
        val id = store.create(draft())
        val orig = File(context.cacheDir, "orig-${System.nanoTime()}.jpg").apply { writeBytes(ByteArray(50)) }
        put2(id, orig)
        val row = db.draftDao().files(id).single()
        assertEquals(50L, row.originalBytes)
        assertEquals(50L, File(root, "$id/${row.originalFile}").length())
        // setFile can choose the original; what goes out is counted.
        assertTrue(store.setFile(row.copy(useOriginal = true, name = "n.jpg")))
        assertEquals(50L, db.draftDao().outgoingBytes(id))
        assertEquals("n.jpg", db.draftDao().file(row.id)!!.name)
        store.removeFile(row.id)
        assertEquals(0, filesOf(id).size)
    }

    private suspend fun put2(id: Long, orig: File) = store.addFile(id, "i.jpg", "image/jpeg", orig) { it.write(ByteArray(10)) }

    @Test fun saveKeepsTextAndOrders() = runBlocking {
        val a = store.create(draft("a"))
        now += 10
        val b = store.create(draft("b"))
        now += 10
        val long = "x".repeat(100_000)
        assertTrue(store.save(store.draft(a).first()!!.draft.copy(text = long)))
        assertEquals(long, store.draft(a).first()!!.draft.text)
        assertEquals(listOf(a, b), store.openDrafts().first().map { it.draft.id })
    }

    @Test fun saveKeepsTheChosenSender() = runBlocking {
        db.account("b")
        val id = store.create(draft())
        assertTrue(store.save(store.draft(id).first()!!.draft.copy(accountId = "b")))
        assertEquals("b", store.draft(id).first()!!.draft.accountId)
    }

    @Test fun sweepRemovesOldStrays() = runBlocking {
        val id = store.create(draft())
        put(id, "a", 3)
        val dir = File(root, id.toString())
        val old = File(dir, "stray.part").apply { writeBytes(ByteArray(2)); setLastModified(now - 2 * 3600_000) }
        val fresh = File(dir, "fresh.part").apply { writeBytes(ByteArray(2)); setLastModified(now - 60_000) }
        store.sweep()
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertEquals(2, filesOf(id).size)
    }

    @Test fun sweep_keeps_signature() = runBlocking {
        val id = store.create(draft())
        assertTrue(store.setSignatureHtml(id, "<p>Sig</p>"))
        File(root, "$id/$SIGNATURE_FILE").setLastModified(now - 2 * 3600_000)
        store.sweep()
        assertEquals("<p>Sig</p>", store.signatureHtml(id))
        // The marker "left out" is an empty file and stays as well.
        assertTrue(store.setSignatureHtml(id, ""))
        File(root, "$id/$SIGNATURE_FILE").setLastModified(now - 2 * 3600_000)
        store.sweep()
        assertEquals("", store.signatureHtml(id))
        assertTrue(store.setSignatureHtml(id, null))
        assertNull(store.signatureHtml(id))
    }
}
