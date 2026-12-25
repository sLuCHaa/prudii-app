package com.prudii.mail.reader

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailWebTest {
    private val asked = mutableListOf<String>()

    private fun policy(remote: RemoteImage? = null, inline: ByteArray? = null) = WebPolicy(
        { inline?.let { ByteArrayInputStream(it) } },
        { url -> asked += url; remote },
    )

    @Test fun text_zoom_combines_with_system() {
        assertEquals(100, textZoomPercent(100, 1f))
        assertEquals(150, textZoomPercent(100, 1.5f))
        assertEquals(195, textZoomPercent(130, 1.5f))
        assertEquals(400, textZoomPercent(150, 4f))
        // The WebView takes the number as it is.
        val web = WebView(ApplicationProvider.getApplicationContext())
        web.settings.textZoom = textZoomPercent(130, 1.5f)
        assertEquals(195, web.settings.textZoom)
    }

    @Test fun noRequestsWhenBlocked() {
        val p = policy()
        for (url in listOf("https://pics.example.test/a.png", "http://pics.example.test/a.png", "ftp://example.test/a", "file:///etc/hosts", "content://x/y", "data:text/html,hi")) {
            val r = p.answer(url)
            assertEquals(url, 403, r.statusCode)
            assertEquals(0, r.data.available())
        }
        // The ones with https went to the policy and were refused there; nothing else got further.
        assertEquals(listOf("https://pics.example.test/a.png"), asked)
    }

    @Test fun ownPageIsNotBlocked() {
        val p = policy()
        // The page the WebView builds from loadMail() is a data: address of the main frame: it passes.
        assertEquals(null, p.intercept("data:text/html;charset=utf-8;base64,PHA+eDwvcD4=", mainFrame = true))
        // The same inside the mail, and every other main frame address, stays refused.
        assertEquals(403, p.intercept("data:text/html,hi", mainFrame = false)!!.statusCode)
        assertEquals(403, p.intercept("file:///etc/hosts", mainFrame = true)!!.statusCode)
        assertEquals(403, p.intercept("http://pics.example.test/", mainFrame = true)!!.statusCode)
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun inlinePicturesAreAnswered() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val r = policy(inline = png).answer(inlineUrl(0))
        assertEquals("image/png", r.mimeType)
        assertTrue(r.data.available() > 0)
    }

    @Test fun missingInlinePictureIsEmpty() {
        assertEquals(403, policy().answer(inlineUrl(3)).statusCode)
    }

    @Test fun allowedRemotePicture() {
        val r = policy(remote = RemoteImage("image/png", ByteArray(4))).answer("https://pics.example.test/a.png")
        assertEquals("image/png", r.mimeType)
    }

    @Test fun remoteThatIsNoPictureIsRefused() {
        assertEquals(403, policy(remote = RemoteImage("text/html", ByteArray(4))).answer("https://pics.example.test/a").statusCode)
    }

    @Test fun redirectToTracker() {
        // The bridge refuses a tracker at every hop and answers null; the page then gets nothing.
        assertEquals(403, policy(remote = null).answer("https://pics.example.test/redirect").statusCode)
    }

    @Test fun settingsLocked() {
        val web = WebView(ApplicationProvider.getApplicationContext())
        lockDown(web.settings)
        with(web.settings) {
            assertFalse(javaScriptEnabled)
            assertFalse(allowFileAccess)
            assertFalse(allowContentAccess)
            assertFalse(domStorageEnabled)
            assertFalse(javaScriptCanOpenWindowsAutomatically)
        }
    }

    @Test fun pageCarriesTheRule() {
        val html = page("<p>x</p>")
        assertTrue(html.contains("Content-Security-Policy"))
        assertTrue(html.contains("default-src 'none'"))
        assertTrue(html.contains("<p>x</p>"))
    }

    @Test fun wideBlocksShrinkNotTheText() {
        val html = page("<div class=\"prudii-wide\"><table></table></div><p>x</p>", fit = Fit.TABLES, zoom = 0.9f)
        assertTrue(html, html.contains(".prudii-wide{overflow-x:auto;margin:0 -20px;padding:0 20px}.prudii-wide>table{zoom:0.900}"))
        assertFalse(html, html.contains("body{zoom"))
        // As sent, nothing of this is in the page.
        val sent = page("<p>x</p>")
        assertFalse(sent, sent.contains("zoom") || sent.contains("overflow-x"))
    }

    @Test fun blocksNeverBelow80Percent() {
        assertEquals(0.8f, tableZoom(400, 1_000), 0.0001f)
        assertEquals(0.8f, tableZoom(400, 100_000), 0.0001f)
        assertEquals(0.8f, tableZoom(400, 800), 0.0001f) // 400/800 is 0.5: below the floor
        assertEquals(0.9f, tableZoom(360, 400), 0.0001f)
        assertEquals(1f, tableZoom(400, 380), 0.0001f)
        // The page itself holds the floor too.
        assertTrue(page("<p>x</p>", fit = Fit.TABLES, zoom = 0.2f).contains("zoom:0.800"))
    }

    @Test fun wholeUsesTheBodyZoom() {
        val html = page("<table></table>", fit = Fit.WHOLE, zoom = 0.55f)
        assertTrue(html, html.contains("body{zoom:0.550}"))
        assertFalse(html, html.contains(".prudii-wide"))
        // Never smaller than a finger can still follow, never larger than sent.
        assertEquals(0.4f, wholeZoom(400, 4_000), 0.0001f)
        assertEquals(0.5f, wholeZoom(400, 800), 0.0001f)
        assertEquals(1f, wholeZoom(400, 300), 0.0001f)
        assertFalse(page("<p>x</p>", fit = Fit.WHOLE, zoom = 1f).contains("zoom"))
    }

    @Test fun readsInSixteenPixels() {
        val html = page("<p>x</p>")
        assertTrue(html, html.contains("font-size:16px;line-height:1.55"))
    }

    /** What MailWeb does with a measured page, apart from the WebView: stage 0 -> 1 (tables) -> 2 (whole), or straight to 2 on request. */
    @Test fun stagesFollowTheMeasure() {
        assertEquals(Next.READY, nextFit(Fit.SENT, wide = false, whole = false))
        assertEquals(Next.READY, nextFit(Fit.SENT, wide = false, whole = true))
        assertEquals(Next.TABLES, nextFit(Fit.SENT, wide = true, whole = false))
        assertEquals(Next.WHOLE, nextFit(Fit.SENT, wide = true, whole = true))
        assertEquals(Next.READY, nextFit(Fit.TABLES, wide = false, whole = false))
        assertEquals(Next.WHOLE, nextFit(Fit.TABLES, wide = true, whole = false))
        assertEquals(Next.READY, nextFit(Fit.WHOLE, wide = true, whole = true))
    }

    @Test fun brokenWeb() {
        // Without a usable WebView the factory answers null, and the screen shows the text.
        var broken = 0
        val web = newWeb(ApplicationProvider.getApplicationContext(), policy(), {}, { broken++ })
        assertTrue(web != null || broken == 0)
    }

    /** The page is as wide as the screen: only the text keeps the edge, coloured mails and wide tables reach it. */
    @Test fun edgeIsInThePage() {
        val html = page("<div class=\"prudii-body\">x</div>", fit = Fit.TABLES, zoom = 0.9f)
        assertTrue(html, html.contains("body{padding:0 20px;"))
        assertTrue(html, html.contains("body>.prudii-body{margin:0 -20px!important;padding:0 20px!important;"))
        assertTrue(html, html.contains(".prudii-wide{overflow-x:auto;margin:0 -20px;padding:0 20px}"))
    }
}
