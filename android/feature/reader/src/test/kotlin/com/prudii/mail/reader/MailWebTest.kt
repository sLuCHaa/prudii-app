package com.prudii.mail.reader

import android.webkit.WebResourceResponse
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
    private val asked = mutableListOf<Int>()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
    private val heic = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte(), 0, 0, 0, 0)
    private val tiff = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2a, 0, 8, 0, 0, 0)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 0, 0)
    private val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"4\" height=\"4\"/>".toByteArray()

    private fun policy(
        remote: RemoteLoad = RemoteLoad.Failed,
        inline: ByteArray? = null,
        heic: (ByteArray) -> ByteArray? = { null },
    ) = WebPolicy(
        { inline?.let { ByteArrayInputStream(it) } },
        { n -> asked += n; remote },
        heic,
    )

    private fun loaded(bytes: ByteArray) = RemoteLoad.Loaded(RemoteImage("image/x", bytes))
    private fun WebResourceResponse.text() = String(data.readBytes())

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
        // Not even an address with https goes anywhere: the page only knows the answers of the reader.
        for (url in listOf("https://pics.example.test/a.png", "http://pics.example.test/a.png", "ftp://example.test/a", "file:///etc/hosts", "content://x/y", "data:text/html,hi", "https://inline.prudii.invalid.example.test/0")) {
            val r = p.answer(url)
            assertEquals(url, 403, r.statusCode)
            assertEquals(0, r.data.available())
        }
        assertEquals(emptyList<Int>(), asked)
    }

    @Test fun ownPageIsNotBlocked() {
        val p = policy()
        // The page the WebView builds from loadMail() is a data: address of the main frame: it passes.
        assertEquals(null, p.intercept("data:text/html;charset=utf-8;base64,PHA+eDwvcD4=", mainFrame = true))
        // A picture as data: inside the mail passes too (the sanitizer made it safe); everything else stays refused.
        assertEquals(null, p.intercept("data:image/png;base64,iVBORw0KGgo=", mainFrame = false))
        assertEquals(403, p.intercept("data:text/html,hi", mainFrame = false)!!.statusCode)
        assertEquals(403, p.intercept("data:application/pdf;base64,AAAA", mainFrame = false)!!.statusCode)
        assertEquals(403, p.intercept("file:///etc/hosts", mainFrame = true)!!.statusCode)
        assertEquals(403, p.intercept("http://pics.example.test/", mainFrame = true)!!.statusCode)
        assertEquals(emptyList<Int>(), asked)
    }

    @Test fun inlinePicturesAreAnswered() {
        val r = policy(inline = png).answer(inlineUrl(0))
        assertEquals("image/png", r.mimeType)
        assertEquals(200, r.statusCode)
        assertTrue(r.data.available() > 0)
    }

    @Test fun inlineTypeComesFromTheBytes() {
        assertEquals("image/svg+xml", policy(inline = svg).answer(inlineUrl(1)).mimeType)
        assertEquals("image/jpeg", policy(inline = jpeg).answer(inlineUrl(2)).mimeType)
        // The counter of a new try does not change what is asked for.
        assertEquals("image/png", policy(inline = png).answer(inlineUrl(0) + "?t=2").mimeType)
    }

    @Test fun missingInlinePictureIsAPlaceholder() {
        val r = policy().answer(inlineUrl(3))
        assertEquals(200, r.statusCode)
        assertEquals("image/svg+xml", r.mimeType)
        assertTrue(r.text().startsWith("<svg"))
    }

    @Test fun unreadableInlinePictureIsAPlaceholder() {
        val r = policy(inline = "<html>no</html>".toByteArray()).answer(inlineUrl(0))
        assertEquals(200, r.statusCode)
        assertEquals("image/svg+xml", r.mimeType)
    }

    @Test fun backgroundThatFailsIsEmpty() {
        val own = policy().answer(inlineUrl(3) + "?b")
        assertEquals(403, own.statusCode)
        assertEquals(0, own.data.available())
        assertEquals(403, policy().answer(remoteUrl(0) + "?b").statusCode)
    }

    @Test fun allowedRemotePicture() {
        val r = policy(remote = loaded(png)).answer(remoteUrl(4))
        assertEquals("image/png", r.mimeType)
        assertEquals(200, r.statusCode)
        assertEquals(listOf(4), asked)
    }

    @Test fun remoteThatIsNoPictureIsAPlaceholder() {
        val r = policy(remote = loaded("<html>x</html>".toByteArray())).answer(remoteUrl(0))
        assertEquals(200, r.statusCode)
        assertEquals("image/svg+xml", r.mimeType)
        assertTrue(r.text().startsWith("<svg"))
    }

    @Test fun failedRemotePictureIsAPlaceholder() {
        val r = policy(remote = RemoteLoad.Failed).answer(remoteUrl(0))
        assertEquals(200, r.statusCode)
        assertEquals("image/svg+xml", r.mimeType)
    }

    @Test fun redirectToTracker() {
        // The bridge refuses a tracker at every hop; the page then gets nothing, not even a placeholder.
        val r = policy(remote = RemoteLoad.Blocked).answer(remoteUrl(0))
        assertEquals(403, r.statusCode)
        assertEquals(0, r.data.available())
    }

    @Test fun strangeInlineAddressesAreRefused() {
        val p = policy(inline = png, remote = loaded(png))
        for (tail in listOf("", "x", "-1", "r", "rx", "r-1", "0/1", "../0")) assertEquals(tail, 403, p.answer(INLINE_HOST + tail).statusCode)
        assertEquals(emptyList<Int>(), asked)
    }

    @Test fun heicBecomesJpeg() {
        val r = policy(inline = heic, heic = { jpeg }).answer(inlineUrl(0))
        assertEquals("image/jpeg", r.mimeType)
        assertEquals(jpeg.toList(), r.data.readBytes().toList())
        assertEquals("image/jpeg", policy(remote = loaded(heic), heic = { jpeg }).answer(remoteUrl(0)).mimeType)
    }

    @Test fun heicThatCannotBeReadIsAPlaceholder() {
        assertEquals("image/svg+xml", policy(inline = heic, heic = { null }).answer(inlineUrl(0)).mimeType)
    }

    @Test fun tiffIsAPlaceholder() {
        val r = policy(inline = tiff).answer(inlineUrl(0))
        assertEquals(200, r.statusCode)
        assertEquals("image/svg+xml", r.mimeType)
        assertEquals("image/svg+xml", policy(remote = loaded(tiff)).answer(remoteUrl(0)).mimeType)
    }

    @Test fun placeholderDoesNotReachOut() {
        val text = policy().answer(inlineUrl(0)).text()
        assertFalse(text, text.contains("<script", ignoreCase = true) || text.contains("href"))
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
        // Only the answers of the reader and pictures inside the mail: no address of the outside is allowed.
        assertTrue(html, html.contains("img-src https://inline.prudii.invalid data:;"))
        assertFalse(html, html.contains("img-src https: "))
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

    @Test fun placeholderBoxIsStyled() {
        val html = page("<p>x</p>")
        assertTrue(html, html.contains(".prudii-nopic{"))
        assertTrue(html, html.contains("currentColor"))
        // After the mail, so the mail cannot hide it.
        assertTrue(html.indexOf(".prudii-nopic{") > html.indexOf("<p>x</p>"))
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
