package com.prudii.mail.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiTheme
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-port")
class AttachmentsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    private val host = FakeHost()
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun show(vararg parts: AttachmentInfo, reduced: Boolean = false) {
        host.mails.value = mapOf(1L to mail(attachments = parts.toList()))
        val model = ReaderViewModel(host, 1, SavedStateHandle(), dispatcher)
        val actions = ReaderActions(null, {}, {}, {}, {}, {}, null, null)
        compose.setContent {
            PrudiiTheme { CompositionLocalProvider(LocalReducedMotion provides reduced) { ReaderScreen(model, actions) } }
        }
    }

    private fun photo(n: Int, bytes: Long = 4_000_000) = attachment("bild$n.png", "image/png", bytes, "p$n")

    private fun png(width: Int = 60, height: Int = 40): File = tmp.newFile().also { file ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForNo(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    @Test fun kind_from_mime_or_ending() {
        fun kind(name: String, mime: String) = kindOf(attachment(name, mime))
        assertEquals(PartKind.PDF, kind("ohne", "application/pdf"))
        assertEquals(PartKind.PDF, kind("Plan.PDF", "application/octet-stream"))
        assertEquals(PartKind.TABLE, kind("a", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        assertEquals(PartKind.DOCUMENT, kind("a", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertEquals(PartKind.TABLE, kind("liste.xlsx", ""))
        assertEquals(PartKind.PICTURE, kind("foto.jpg", "application/octet-stream"))
        assertEquals(PartKind.PICTURE, kind("foto", "IMAGE/JPEG"))
        // Android can not read these in the app.
        assertEquals(PartKind.OTHER, kind("foto.png", "image/svg+xml"))
        assertEquals(PartKind.OTHER, kind("a.zip", "application/zip"))
        assertEquals(PartKind.OTHER, kind("a", "application/octet-stream"))
        // The sign tells the real ending, whatever the type says.
        assertEquals("EXE", signOf(attachment("rechnung.pdf.exe", "application/pdf")))
        assertNull(signOf(attachment("ohne", "application/octet-stream")))
    }

    @Test fun sizes_in_one_unit() {
        assertEquals("4.8 MB", sizeText(4_800_000, Locale.US))
        assertEquals("4,8 MB", sizeText(4_800_000, Locale.GERMANY).replace('\u00a0', ' '))
        assertEquals("0.1 kB", sizeText(12, Locale.US))
        assertEquals("0.4", sizeWithin(400_000, 4_800_000, Locale.US))
        assertEquals("4.8", sizeWithin(9_000_000, 4_800_000, Locale.US))
    }

    @Test fun long_name_keeps_its_ending() {
        val name = "Ausschreibung_Hallenneubau_Los_3_Stahlbau_und_Fassade_endgueltige_Fassung_v12.pdf"
        show(attachment(name))
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(name).performScrollTo()
        val node = compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
        val layout = layouts.single()
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0))
        // The last letters stand at the right edge, not behind it: the middle is what is missing.
        val last = layout.getBoundingBox(name.length - 1)
        assertTrue("$last in ${layout.size}", last.width > 0f && last.right <= layout.size.width + 1f)
        compose.onNodeWithTag("attMenu").performClick()
        compose.onNodeWithTag("fullName").assertTextEquals(name)
    }

    @Test fun chip_counts_and_jumps() {
        show(*Array(12) { attachment("plan$it.pdf", bytes = 1_500_000, part = "$it") })
        compose.onNodeWithText("12 attachments, 18 MB").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("plan3.pdf").assertIsDisplayed()
    }

    @Test fun a_sum_with_an_unknown_size_is_not_told() {
        show(attachment(), attachment("b.pdf", bytes = 0, part = "3"))
        compose.onNodeWithTag("attachmentsChip").assertTextEquals("2 attachments")
    }

    @Test fun failed_row_loads_again_on_tap() {
        host.partResult = { PartResult.Offline }
        show(attachment())
        compose.onNodeWithText("plan.pdf").performScrollTo().performClick()
        compose.onNodeWithTag("attState", useUnmergedTree = true).assertTextContains("No connection. Tap to try again.")
        compose.onNodeWithText("plan.pdf").performClick()
        assertEquals(2, host.partCalls)
    }

    @Test fun a_running_load_can_be_cancelled() {
        host.partResult = { CompletableDeferred<PartResult>().await() }
        show(attachment(bytes = 4_800_000))
        compose.onNodeWithText("plan.pdf").performScrollTo().performClick()
        compose.onNodeWithText("0.0 of 4.8 MB", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("cancel").performClick()
        compose.onNodeWithTag("cancel").assertDoesNotExist()
        compose.onNodeWithTag("attMenu").assertExists()
    }

    @Test fun viewer_pages_through_all_pictures() {
        val file = png()
        host.partResult = { PartResult.Ready(file) }
        show(photo(1), attachment(), photo(2), photo(3))
        compose.onNodeWithTag("picture0").performScrollTo().performClick()
        waitFor("picture")
        compose.waitForIdle()
        compose.onNodeWithText("Picture 1 of 3").assertIsDisplayed()
        assertEquals(listOf("bild1.png"), host.asked)
        compose.onNodeWithTag("viewer").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText("Picture 2 of 3").assertIsDisplayed()
        compose.onNodeWithTag("viewerName").assertTextEquals("bild2.png")
        // It is fetched once the viewer rests on it, not while it is passed.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(listOf("bild1.png", "bild2.png"), host.asked)
        compose.onNodeWithContentDescription("Close picture").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("viewer").assertDoesNotExist()
    }

    @Test fun pulling_down_closes_from_96_dp_on() {
        val file = png()
        host.partResult = { PartResult.Ready(file) }
        show(photo(1))
        compose.onNodeWithTag("picture0").performScrollTo().performClick()
        waitFor("picture")
        compose.waitForIdle()
        fun pull(dp: Int) = compose.onNodeWithTag("viewer").performTouchInput { swipe(center, center + Offset(0f, dp * density), 300) }
        pull(70)
        compose.waitForIdle()
        compose.onNodeWithTag("viewer").assertIsDisplayed()
        pull(180)
        compose.waitForIdle()
        compose.onNodeWithTag("viewer").assertDoesNotExist()
    }

    @Test fun back_closes_the_viewer_and_not_the_mail() {
        val file = png()
        host.partResult = { PartResult.Ready(file) }
        show(photo(1), reduced = true)
        compose.onNodeWithTag("picture0").performScrollTo().performClick()
        waitFor("picture")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForNo("viewer")
        assertTrue(!compose.activity.isFinishing)
        compose.onNodeWithTag("picture0").assertExists()
    }

    @Test fun a_broken_picture_says_so() {
        val file = tmp.newFile().apply { writeText("kein Bild") }
        host.partResult = { PartResult.Ready(file) }
        show(photo(1))
        compose.onNodeWithTag("picture0").performScrollTo().performClick()
        waitFor("viewerFailed")
        compose.onNodeWithText("This picture can not be shown").assertExists()
    }

    @Test fun the_preview_shows_the_whole_page_up_to_one_and_a_half_times_its_width() {
        // A4: the whole page, not a strip of its head.
        assertEquals(1415, previewHeight(595, 842, 1000))
        // US letter, and a page on its side.
        assertEquals(1294, previewHeight(612, 792, 1000))
        assertEquals(707, previewHeight(842, 595, 1000))
        // A very long page is cut at the limit; the drawing is smaller than the page, so the top is what shows.
        assertEquals(1500, previewHeight(595, 5000, 1000))
        assertEquals(1, previewHeight(1000, 0, 1000))
    }

    @Test fun broken_pdf_has_no_preview() {
        val file = tmp.newFile().apply { writeText("%PDF-1.4 kaputt") }
        assertNull(readPage(file, 300))
        host.partResult = { PartResult.Ready(file) }
        show(attachment())
        compose.onNodeWithText("plan.pdf").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pdfPreview", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("attState", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun save_all_from_two_on() {
        show(attachment(), attachment("b.pdf", part = "3"))
        compose.onNodeWithTag("saveAll").performScrollTo().assertIsDisplayed()
    }

    @Test fun one_attachment_needs_no_save_all() {
        show(attachment())
        compose.onNodeWithTag("saveAll").assertDoesNotExist()
    }

    @Test fun tiles_are_read_as_large_as_needed() {
        assertEquals(8, tileSample(4000, 3000, 500, 375))
        assertEquals(1, tileSample(400, 300, 500, 375))
        // A picture as long as a scroll does not fill the memory.
        val coarse = tileSample(1000, 40_000, 500, 375)
        assertTrue((1000 / coarse) * (40_000 / coarse) <= 4_000_000)
        assertEquals(30 to 20, readPicture(png(600, 400), 30 to 10)!!.let { it.width to it.height })
        assertEquals(60 to 40, readPicture(png())!!.let { it.width to it.height })
    }

    @Test fun pictures_are_read_with_the_longer_side_at_most_2048() {
        assertEquals(1, sampleSize(2000, 1500))
        assertEquals(2, sampleSize(4000, 3000))
        // 8190 x 8190 used to be read at 4095 x 4095: 67 MB.
        assertEquals(4, sampleSize(8190, 8190))
        assertEquals(8, sampleSize(12_000, 40_000).coerceAtMost(8))
        listOf(1 to 1, 2049 to 100, 100 to 5000, 8190 to 8190, 30_000 to 30_000).forEach { (w, h) ->
            val sample = sampleSize(w, h)
            assertTrue("$w x $h", (w / sample) <= 2048 && (h / sample) <= 2048)
        }
    }

    @Test fun a_pdf_that_took_the_app_down_is_not_drawn_again() {
        val file = tmp.newFile().apply { writeText("%PDF-1.4 kaputt") }
        // A normal try leaves no mark, whatever it ends in.
        assertNull(readPage(file, 300))
        assertTrue(!renderMark(file).exists())
        // A mark that was never taken away: the last try did not come back.
        renderMark(file).createNewFile()
        assertNull(readPage(file, 300))
        assertTrue(renderMark(file).exists())
    }

    @Test fun the_activity_is_found_behind_a_wrapper() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).get()
        assertEquals(activity, activityOf(android.content.ContextWrapper(android.content.ContextWrapper(activity))))
        assertNull(activityOf(android.content.ContextWrapper(androidx.test.core.app.ApplicationProvider.getApplicationContext())))
    }

    @Test fun every_way_to_hold_the_camera() {
        // Whether left stays left of right and top stays above bottom for the two corners of what is stored.
        fun corners(orientation: Int): Pair<Boolean, Boolean> {
            val points = floatArrayOf(0f, 0f, 60f, 40f)
            turnOf(orientation)?.mapPoints(points)
            return (points[0] < points[2]) to (points[1] < points[3])
        }
        val expected = mapOf(
            ExifInterface.ORIENTATION_NORMAL to (true to true), ExifInterface.ORIENTATION_FLIP_HORIZONTAL to (false to true),
            ExifInterface.ORIENTATION_ROTATE_180 to (false to false), ExifInterface.ORIENTATION_FLIP_VERTICAL to (true to false),
            ExifInterface.ORIENTATION_TRANSPOSE to (true to true), ExifInterface.ORIENTATION_ROTATE_90 to (false to true),
            ExifInterface.ORIENTATION_TRANSVERSE to (false to false), ExifInterface.ORIENTATION_ROTATE_270 to (true to false),
        )
        for ((orientation, place) in expected) assertEquals("$orientation", place, corners(orientation))
    }

    @Test fun zoom_stays_under_the_fingers() {
        val room = Size(400f, 800f)
        val fit = fitRect(Size(800f, 600f), room)
        assertEquals(Rect(0f, 250f, 400f, 550f), fit)
        // The point under the finger keeps its place.
        val at = Offset(50f, 30f)
        val offset = zoomAt(Offset.Zero, 1f, 2f, at)
        assertEquals(at, offset + at * 2f)
        // Not beyond the edges; what is lower than the screen stays in the middle.
        assertEquals(Offset(200f, 0f), keepInside(Offset(900f, 900f), 2f, fit.size, room))
    }
}
