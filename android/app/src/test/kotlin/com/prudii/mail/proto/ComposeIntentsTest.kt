package com.prudii.mail.proto

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.prudii.mail.ComposeIntents
import com.prudii.mail.Handled
import com.prudii.mail.MAX_QUOTE_CHARS
import com.prudii.mail.Note
import com.prudii.mail.ComposeBridge
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeIntentsTest : ProtoTestBase() {
    @get:Rule val tmp = TemporaryFolder()

    private fun intents(): ComposeIntents {
        Robolectric.buildContentProvider(PickedProvider::class.java).create("example.test")
        return ComposeIntents(app, sync, ComposeBridge(app, sync))
    }

    private fun handle(intent: Intent) = runBlocking { intents().handle(intent) }
    private fun opened(h: Handled) = h as Handled.Opened
    private fun draft(id: Long) = runBlocking { sync.drafts.draft(id).first()!! }
    private fun allDrafts() = runBlocking { sync.mail.db.draftDao().ofAccount("a") }

    private fun picture(name: String): Uri {
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val file = tmp.newFile(name)
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).apply { setLatLong(48.137, 11.575); saveAttributes() }
        PickedProvider.files[file.name] = file
        return Uri.parse("content://example.test/${file.name}?type=image/jpeg")
    }

    @Test fun mailtoMakesOneDraft() {
        addAccount("a")
        val h = opened(handle(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:b@example.test?subject=Hi&cc=c@example.test&body=Text"))))
        val d = draft(h.draftId).draft
        assertEquals(listOf("b@example.test"), d.to.map { it.address })
        assertEquals(listOf("c@example.test"), d.cc.map { it.address })
        assertEquals("Hi", d.subject)
        assertTrue(d.text.startsWith("Text"))
        assertEquals(1, allDrafts().size)
    }

    @Test fun once() {
        addAccount("a")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:b@example.test"))
        val c = intents()
        runBlocking {
            assertTrue(c.handle(intent) is Handled.Opened)
            // A turn of the screen or a return from the recent apps hands over the same intent again.
            assertEquals(Handled.Skipped, c.handle(intent))
        }
        assertEquals(1, allDrafts().size)
    }

    @Test fun fromHistoryIsIgnored() {
        addAccount("a")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "x")
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(Handled.Skipped, handle(intent))
        assertEquals(0, allDrafts().size)
    }

    @Test fun sharedFiles() {
        addAccount("a")
        val uris = arrayListOf(picture("1.jpg"), picture("2.jpg"), picture("3.jpg"))
        val h = opened(handle(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)))
        val files = runBlocking { sync.mail.db.draftDao().files(h.draftId) }
        assertEquals(3, files.size)
        assertTrue(files.all { it.locationRemoved })
        assertEquals(emptySet<Note>(), h.notes)
    }

    @Test fun foreignSchemesAndOwnProviderAreNotAttached() {
        addAccount("a")
        val own = Uri.parse("content://${app.packageName}.export/parts/x")
        val uris = arrayListOf(Uri.parse("file:///data/x"), own, picture("1.jpg"))
        val h = opened(handle(Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)))
        assertEquals(1, runBlocking { sync.mail.db.draftDao().files(h.draftId) }.size)
        assertTrue(Note.FILE_REFUSED in h.notes)
    }

    @Test fun sharedText() {
        addAccount("a")
        val h = opened(handle(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Betreff").putExtra(Intent.EXTRA_TEXT, "Inhalt")))
        val d = draft(h.draftId).draft
        assertEquals("Betreff", d.subject)
        assertTrue(d.text.startsWith("Inhalt"))
    }

    @Test fun longTextIsCut() {
        addAccount("a")
        val h = opened(handle(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "x".repeat(MAX_QUOTE_CHARS + 50))))
        assertTrue(Note.TEXT_CUT in h.notes)
        assertEquals(MAX_QUOTE_CHARS, draft(h.draftId).draft.text.length)
    }

    @Test fun noAccount() {
        assertEquals(Handled.NoAccount, handle(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:b@example.test"))))
        assertEquals(0, allDrafts().size)
    }

    @Test fun badInputDoesNotCrash() {
        addAccount("a")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, "not a uri").putExtra(Intent.EXTRA_TEXT, 5)
        assertTrue(handle(intent) is Handled.Opened)
        assertEquals(Handled.Skipped, handle(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test"))))
    }
}
