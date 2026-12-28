package com.prudii.mail.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.PrudiiTheme
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opens made-up mails in the real reader. The pictures of them land in the files folder of the test app (`shots`). */
class MailLookDeviceTest {
    private class Host(private val mail: ReaderMail) : ReaderHost {
        override fun mail(id: Long): Flow<ReaderMail?> = flowOf(mail)
        override fun thread(id: Long): Flow<List<MailRow>> = flowOf(emptyList())
        override fun remoteImagesAllowed(accountId: String) = flowOf(false)
        override suspend fun complete(mailId: Long) = true
        override suspend fun recheck(mailId: Long) = Unit
        override suspend fun part(mailId: Long, part: AttachmentInfo, onBytes: (Long) -> Unit): PartResult = error("no parts")
        override suspend fun remoteImage(url: String, showTracked: Boolean): RemoteLoad = RemoteLoad.Failed
        override suspend fun allowSender(mailId: Long) = Unit
        override fun folders(accountId: String): Flow<List<FolderRow>> = flowOf(emptyList())
        override fun openLink(url: String) = true
        override fun share(file: File, name: String, mime: String) = Unit
        override fun open(file: File, name: String, mime: String) = true
        override fun shareName(name: String, mime: String, taken: Set<String>) = name
    }

    private val instr = InstrumentationRegistry.getInstrumentation()

    private fun web(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) }
        else -> null
    }

    private fun show(name: String, html: String?, look: DarkMode, text: String = "", check: (WebView?, Bitmap) -> Unit = { _, _ -> }) {
        val mail = ReaderMail(
            1, "a", "Testmail $name", "Jona Beispiel", "jona@example.test", "mia@example.test", 1_770_000_000_000, true, false, FolderRole.INBOX,
            text, html, emptyList(), emptyList(), ScamLevel.NONE, emptyList(), true,
        )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val vm = ReaderViewModel(Host(mail), 1, SavedStateHandle())
                activity.setContent { PrudiiTheme(look) { ReaderScreen(vm, ReaderActions({}, {}, {}, {}, {}, {}, null, null)) } }
            }
            Thread.sleep(3_000)
            val shot = instr.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            val dir = File(instr.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
            File(dir, "$name-${look.name.lowercase()}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (InstrumentationRegistry.getArguments().getString("onlyShots") == null) scenario.onActivity { check(web(it.window.decorView), shot) }
        }
    }

    /** No sideways scrolling, and the page is as high as its mail. */
    private fun fits(web: WebView?, @Suppress("UNUSED_PARAMETER") shot: Bitmap) {
        assertFalse("scrolls sideways at ${web!!.scale}", web.canScrollHorizontally(1))
        assertFalse("cut off", web.canScrollVertically(1))
        @Suppress("DEPRECATION")
        val content = web.contentHeight * web.scale
        assertEquals("rest below the mail", content, web.height.toFloat(), 4 * web.resources.displayMetrics.density)
    }

    /** How much of the page is bright. */
    private fun bright(web: WebView, shot: Bitmap): Double {
        val at = IntArray(2).also { web.getLocationOnScreen(it) }
        val end = minOf(at[1] + web.height, shot.height * 9 / 10)
        var bright = 0
        var all = 0
        for (y in at[1] until end step 7) for (x in at[0] until at[0] + web.width step 7) {
            all++
            if (Color.luminance(shot.getPixel(x, y)) > 0.6f) bright++
        }
        return bright.toDouble() / all
    }

    private fun darkGround(web: WebView?, shot: Bitmap) {
        fits(web, shot)
        val share = bright(web!!, shot)
        assertTrue("$share of the page is bright", share < 0.25)
    }

    @Test fun newsletter() {
        show("newsletter", TestMails.newsletter, DarkMode.LIGHT, check = ::fits)
        show("newsletter", TestMails.newsletter, DarkMode.DARK, check = ::darkGround)
    }

    @Test fun lightTemplate() {
        show("hell", TestMails.light, DarkMode.LIGHT, check = ::fits)
        show("hell", TestMails.light, DarkMode.DARK, check = ::darkGround)
    }

    @Test fun darkTemplate() {
        show("dunkel", TestMails.dark, DarkMode.LIGHT, check = ::fits)
        show("dunkel", TestMails.dark, DarkMode.DARK, check = ::darkGround)
    }

    @Test fun plainText() {
        show("nurtext", null, DarkMode.LIGHT, TestMails.PLAIN)
        show("nurtext", null, DarkMode.DARK, TestMails.PLAIN)
    }

    @Test fun replies() {
        show("antworten", TestMails.replies, DarkMode.LIGHT, check = ::fits)
        show("antworten", TestMails.replies, DarkMode.DARK, check = ::darkGround)
    }

    @Test fun longMailIsNotCut() = show("lang", "<p>Absatz mit etwas Text.</p>".repeat(400), DarkMode.DARK, check = ::darkGround)

    /** A table that is too wide shrinks in its frame (not below 80 %); the text beside it stays as it is. */
    @Test fun wideMailIsScaled() = show(
        "breit", "<table><tr>" + "<td style=\"white-space:nowrap;padding:8px\">Spalte mit Text</td>".repeat(5) + "</tr></table><p>Text darunter</p>",
        DarkMode.DARK, check = ::fits,
    )

    /** What is wide and no table cannot shrink in a frame: then the whole page does. */
    @Test fun wideTextIsScaledAsAWhole() = show(
        "breittext", "<p style=\"white-space:nowrap\">" + "Ein langer Satz ohne Umbruch ".repeat(8) + "</p><p>Text darunter</p>",
        DarkMode.DARK, check = ::fits,
    )

    @Test fun twoFingersEnlarge() {
        val mail = ReaderMail(
            1, "a", "Testmail zoom", "Jona Beispiel", "jona@example.test", "mia@example.test", 1_770_000_000_000, true, false, FolderRole.INBOX,
            "", TestMails.newsletter, emptyList(), emptyList(), ScamLevel.NONE, emptyList(), true,
        )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val vm = ReaderViewModel(Host(mail), 1, SavedStateHandle())
                activity.setContent { PrudiiTheme(DarkMode.LIGHT) { ReaderScreen(vm, ReaderActions({}, {}, {}, {}, {}, {}, null, null)) } }
            }
            Thread.sleep(3_000)
            var before = 0
            val at = IntArray(2)
            var width = 0
            scenario.onActivity { web(it.window.decorView)!!.let { web -> before = range(web); web.getLocationOnScreen(at); width = web.width } }
            pinch(at[0] + width / 2f, at[1] + width / 2f, 60f, width / 3f)
            Thread.sleep(1_500)
            scenario.onActivity { activity ->
                val after = range(web(activity.window.decorView)!!)
                assertTrue("$before -> $after", after > before * 1.3)
            }
        }
    }

    /** How wide the page is on the screen. */
    private fun range(web: WebView): Int =
        View::class.java.getDeclaredMethod("computeHorizontalScrollRange").apply { isAccessible = true }.invoke(web) as Int

    /** Two fingers move apart, above and below the middle. */
    private fun pinch(x: Float, y: Float, from: Float, to: Float) {
        val start = SystemClock.uptimeMillis()
        val props = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, fingers: Int, gap: Float) {
            val places = Array(2) { i -> MotionEvent.PointerCoords().apply { this.x = x; this.y = if (i == 0) y - gap else y + gap; pressure = 1f; size = 1f } }
            val event = MotionEvent.obtain(
                start, SystemClock.uptimeMillis(), action, fingers, props, places, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            instr.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 1, from)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 2, from)
        for (step in 1..20) {
            Thread.sleep(16)
            send(MotionEvent.ACTION_MOVE, 2, from + (to - from) * step / 20)
        }
        send(MotionEvent.ACTION_POINTER_UP or second, 2, to)
        send(MotionEvent.ACTION_UP, 1, to)
    }
}
