package com.prudii.mail.proto

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.prudii.mail.COMPOSE_CACHE
import com.prudii.mail.ComposeBridge
import com.prudii.mail.clearComposeCache
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.MAX_FILES_BYTES
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.junit.runner.RunWith

/** Serves the files of a test as if a picker had given them. */
class PickedProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = uri.getQueryParameter("type")
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(files.getValue(uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    companion object { val files = mutableMapOf<String, File>() }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeBridgeTest : ProtoTestBase() {
    @get:Rule val tmp = TemporaryFolder()

    private val bridge get() = ComposeBridge(app, sync)

    private fun senderOf(id: Long) = runBlocking { sync.drafts.draft(id).first()!!.draft.accountId }

    private fun bridgeAndDraft(): Pair<ComposeBridge, Long> {
        Robolectric.buildContentProvider(PickedProvider::class.java).create("example.test")
        addAccount("a")
        val draft = runBlocking {
            sync.drafts.create(
                DraftEntity(
                    accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                    to = emptyList(), cc = emptyList(), bcc = emptyList(), subject = "", text = "",
                    quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
                ),
            )
        }
        return ComposeBridge(app, sync) to draft
    }

    private fun picked(file: File, type: String): Uri {
        PickedProvider.files[file.name] = file
        return Uri.parse("content://example.test/${file.name}?type=$type")
    }

    private fun picture(w: Int, h: Int, gps: Boolean, junk: Long = 0): File {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        var seed = 7
        for (y in 0 until h) {
            for (x in 0 until w) { seed = seed * 1103515245 + 12345; row[x] = Color.rgb((seed shr 16) and 255, (seed shr 8) and 255, seed and 255) }
            b.setPixels(row, 0, w, 0, y, w, 1)
        }
        val file = tmp.newFile("pic.jpg")
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        if (gps) ExifInterface(file.path).apply { setLatLong(48.137, 11.575); saveAttributes() }
        if (junk > 0) java.io.RandomAccessFile(file, "rw").use { it.setLength(it.length() + junk) }
        return file
    }

    private fun rows(draft: Long) = runBlocking { sync.mail.db.draftDao().files(draft) }

    @Test fun pictureIsShrunkAndKeepsTheOriginal() {
        val (bridge, draft) = bridgeAndDraft()
        val file = picture(3000, 2000, gps = true)
        val result = runBlocking { bridge.addFile(draft, picked(file, "image/jpeg")) }
        assertTrue("$result", result is AddResult.Added)
        val row = rows(draft).single()
        assertTrue(row.locationRemoved)
        assertTrue(row.originalFile != null && row.bytes < row.originalBytes!!)
        // (The cache copies are not checked here: on Windows a mapped file cannot be deleted before it is collected.)
    }

    @Test fun limitCountsAfterShrinking() {
        val (bridge, draft) = bridgeAndDraft()
        val file = picture(3000, 2000, gps = false, junk = 30L shl 20)
        assertTrue(file.length() > MAX_FILES_BYTES)
        val result = runBlocking { bridge.addFile(draft, picked(file, "image/jpeg")) }
        assertTrue("$result", result is AddResult.Added)
        assertTrue(rows(draft).single().bytes < MAX_FILES_BYTES)
    }

    @Test fun bigPlainFileIsTooLarge() {
        val (bridge, draft) = bridgeAndDraft()
        val file = tmp.newFile("big.bin").also { java.io.RandomAccessFile(it, "rw").use { f -> f.setLength(26L shl 20) } }
        assertEquals(AddResult.TooLarge, runBlocking { bridge.addFile(draft, picked(file, "application/octet-stream")) })
        assertTrue(rows(draft).isEmpty())
        assertTrue(File(app.cacheDir, COMPOSE_CACHE).listFiles().orEmpty().isEmpty())
    }

    @Test fun missingSourceIsUnreadable() {
        val (bridge, draft) = bridgeAndDraft()
        val gone = Uri.parse("content://example.test/none.bin")
        assertEquals(AddResult.Unreadable, runBlocking { bridge.addFile(draft, gone) })
    }

    @Test fun staleCacheIsSwept() {
        val dir = File(app.cacheDir, COMPOSE_CACHE).also { it.mkdirs() }
        File(dir, "left-over").writeText("x")
        clearComposeCache(app)
        assertFalse(dir.exists())
    }

    @Test fun chosenAccountIsTheSender() {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        assertEquals("b", senderOf(runBlocking { bridge.newDraft("b") }!!))
    }

    @Test fun withoutChoiceTheLastUsedOneIsTheSender() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        val first = bridge.newDraft("b")!!
        val saved = sync.drafts.draft(first).first()!!.draft
        assertTrue(bridge.save(saved))
        assertEquals("b", senderOf(bridge.newDraft(null)!!))
    }

    @Test fun withoutChoiceAndHistoryTheFirstIsTheSender() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        assertEquals("a", senderOf(bridge.newDraft(null)!!))
    }

    @Test fun noAccountNoDraft() = runBlocking {
        assertNull(bridge.newDraft(null))
    }

    @Test fun anAccountWithoutSmtpCannotSend() = runBlocking {
        addAccount("a")
        val list = bridge.accounts().first()
        assertEquals(1, list.size)
        assertFalse(list.single().canSend)
    }

    @Test fun theChosenSenderIsKept() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        val id = bridge.newDraft("a")!!
        assertTrue(bridge.save(sync.drafts.draft(id).first()!!.draft.copy(accountId = "b")))
        assertEquals("b", senderOf(id))
    }

    @Test fun cutOffPictureWithLocationGoesWithoutIt() {
        val (bridge, draft) = bridgeAndDraft()
        val file = picture(1200, 900, gps = true)
        val cut = tmp.newFile("cut.jpg").also { it.writeBytes(file.readBytes().let { b -> b.copyOf(b.size / 2) }) }
        val result = runBlocking { bridge.addFile(draft, picked(cut, "image/jpeg")) }
        assertTrue("$result", result is AddResult.Added)
        assertTrue(rows(draft).single().locationRemoved)
    }

    @Test fun pictureWithTheWrongTypeIsCleanedToo() {
        val (bridge, draft) = bridgeAndDraft()
        val result = runBlocking { bridge.addFile(draft, picked(picture(3000, 2000, gps = true), "application/octet-stream")) }
        assertTrue("$result", result is AddResult.Added)
        assertEquals("image/jpeg", rows(draft).single().mime)
        assertTrue(rows(draft).single().locationRemoved)
    }

    @Test fun pictureThatCannotBeCleanedIsNotAttached() {
        val (bridge, draft) = bridgeAndDraft()
        val webp = tmp.newFile("x.webp").also { it.writeBytes("RIFF".toByteArray() + byteArrayOf(40, 0, 0, 0) + "WEBPVP8 ".toByteArray() + ByteArray(40) { 3 }) }
        assertEquals(AddResult.Unreadable, runBlocking { bridge.addFile(draft, picked(webp, "image/webp")) })
        assertTrue(rows(draft).isEmpty())
    }

    @Test fun namesAreCleaned() {
        assertEquals("ab.jpg", com.prudii.mail.cleanName("a\u0000/b\n.jpg"))
        assertEquals("file", com.prudii.mail.cleanName(" / "))
        assertEquals(120, com.prudii.mail.cleanName("x".repeat(500)).length)
    }

    /** The reported case: a Gmail account with a signature gets it in a new mail and in a reply, with the default switches. */
    @Test fun aGmailAccountWithASignatureGetsItInNewMailAndReply() {
        addAccount("g", GMAIL)
        sync.signatures.set("g", "<p>Html</p>")
        assertEquals("<p>Html</p>", runBlocking { bridge.accountSignatureHtml("g", DraftKind.NEW) })
        assertEquals("<p>Html</p>", runBlocking { bridge.accountSignatureHtml("g", DraftKind.REPLY) })
        val id = runBlocking { bridge.newDraft("g")!! }
        assertEquals("g", senderOf(id))
    }
}
