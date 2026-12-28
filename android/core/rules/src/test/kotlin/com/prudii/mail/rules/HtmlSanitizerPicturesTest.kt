package com.prudii.mail.rules

import java.util.Base64
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerPicturesTest {
    private class Source(val own: Map<String, String> = emptyMap()) : PictureSource {
        val asked = ArrayList<String>()
        override fun own(ref: String, alt: String, background: Boolean): String? {
            asked += ref
            return own[ref]
        }
        override fun remote(url: String, background: Boolean) = "https://inline.test/r?u=" + url.length + (if (background) "&b" else "")
    }

    private fun scan(html: String, remote: Boolean = true, source: PictureSource? = Source()) = HtmlSanitizer.scan(html, remote, source)
    private fun imgs(html: String) = Jsoup.parseBodyFragment(html).select("img")
    private val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1\" height=\"1\"/>"

    @Test fun ownPictureGetsItsAddress() {
        val out = scan("<img src=\"blob:https://m.test/u\" alt=\"a.jpg\">", source = Source(mapOf("blob:https://m.test/u" to "https://inline.test/0")))
        assertEquals("https://inline.test/0", imgs(out.html).single().attr("src"))
        assertTrue(out.missing.isEmpty())
    }

    @Test fun absoluteAddressOfAnEmbeddedPartUsesThePart() {
        val ref = "https://h.example.test/a.png"
        val source = Source(mapOf(ref to "https://inline.test/0"))
        val out = scan("<img src=\"$ref\">", remote = false, source = source)
        assertEquals("https://inline.test/0", imgs(out.html).single().attr("src"))
        assertEquals(0, out.heldBack)
        assertTrue(out.remoteImages.isEmpty())
        assertTrue(source.asked.single() == ref)
    }

    @Test fun absoluteAddressWithoutEmbeddedPartStaysRemote() {
        val out = scan("<img src=\"https://h.example.test/a.png\">", remote = false)
        assertEquals(1, out.heldBack)
    }

    @Test fun unresolvedBecomesPlaceholderNotBrokenSymbol() {
        val out = scan("<p><img src=\"blob:https://m.test/u\" alt=\"Foto.jpg\"></p>")
        assertTrue(imgs(out.html).isEmpty())
        assertEquals("Foto.jpg", Jsoup.parseBodyFragment(out.html).select("span.prudii-nopic").single().text())
        assertEquals(listOf("Foto.jpg"), out.missing)
    }

    @Test fun tinyUnresolvedIsRemoved() {
        val out = scan("<img src=\"cid:x\" width=\"1\" height=\"1\">")
        assertFalse(out.html.contains("prudii-nopic"))
        assertTrue(out.missing.isEmpty())
    }

    @Test fun everyKeptImageHasEmptyAlt() {
        val out = scan("<img src=\"https://a.example.test/x.png\" alt=\"Hello\">")
        val img = imgs(out.html).single()
        assertEquals("", img.attr("alt"))
        assertEquals("Hello", img.attr("aria-label"))
    }

    @Test fun remoteGoesThroughSource() {
        val out = scan("<img src=\"https://a.example.test/x.png\">")
        assertTrue(imgs(out.html).single().attr("src").startsWith("https://inline.test/r"))
        assertTrue("https://a.example.test/x.png" in out.remoteImages)
    }

    @Test fun heldBackWithAltIsPlaceholder() {
        val out = scan("<img src=\"https://a.example.test/x.png\" alt=\"Logo\">", remote = false)
        assertEquals(1, out.heldBack)
        assertEquals("Logo", Jsoup.parseBodyFragment(out.html).select("span.prudii-nopic").single().text())
    }

    @Test fun heldBackWithoutAltIsGone() {
        val out = scan("<p>t</p><img src=\"https://a.example.test/x.png\">", remote = false)
        assertTrue(imgs(out.html).isEmpty())
        assertFalse(out.html.contains("prudii-nopic"))
    }

    @Test fun trackerNeverGetsThrough() {
        val out = scan("<img src=\"https://t.tracker-example.test/p.gif\" width=\"1\" height=\"1\"><img src=\"https://a.example.test/a.png\" srcset=\"https://t.tracker-example.test/p.gif 1x\">")
        assertEquals(1, out.trackers.size)
        assertFalse(out.html.contains("tracker-example"))
    }

    @Test fun trackerBehindSpaceTrickIsStillATracker() {
        val out = HtmlSanitizer.scan("<img src=\"https://img.\u0020tracker-example.test/p.png\">", true, Source())
        assertFalse(out.html.contains("tracker-example"))
        assertTrue(out.remoteImages.none { it.contains("tracker-example") })
    }

    @Test fun spaceInsideBecomesPercent() {
        val out = scan("<img src=\"https://a.example.test/my pic.png\">", source = null)
        assertEquals("https://a.example.test/my%20pic.png", imgs(out.html).single().attr("src"))
        assertTrue("https://a.example.test/my%20pic.png" in out.remoteImages)
    }

    @Test fun umlautAndIdnAreAscii() {
        val out = scan("<img src=\"https://bücher.example/ä.png\">", source = null)
        assertEquals("https://xn--bcher-kva.example/%C3%A4.png", imgs(out.html).single().attr("src"))
    }

    @Test fun srcsetWithoutSrcTakesFirstCandidate() {
        val out = scan("<img srcset=\"https://a.example.test/s.png 1x, https://a.example.test/b.png 2x\">", source = null)
        assertEquals("https://a.example.test/s.png", imgs(out.html).single().attr("src"))
    }

    @Test fun srcsetCandidateStillHeldBackWhenRemoteOff() {
        val out = scan("<img srcset=\"https://a.example.test/s.png 1x\">", remote = false, source = null)
        assertEquals(1, out.heldBack)
        assertTrue(out.remoteImages.isEmpty())
    }

    @Test fun pictureSourceIsUsedWhenImgHasNoSrc() {
        val out = scan("<picture><source srcset=\"https://a.example.test/p.webp 1x\"><img alt=\"x\"></picture>", source = null)
        assertEquals("https://a.example.test/p.webp", imgs(out.html).single().attr("src"))
    }

    @Test fun imageSetKeepsFirstAddressAndChecksIt() {
        val out = scan("<div style=\"background:image-set('https://a.example.test/i.png' 1x, 'https://a.example.test/j.png' 2x)\">x</div>", source = null)
        assertTrue(out.html.contains("https://a.example.test/i.png"))
        assertFalse(out.html.contains("j.png"))
        val tracked = scan("<div style=\"background:image-set('https://t.tracker-example.test/i.png' 1x)\">x</div>", source = null)
        assertFalse(tracked.html.contains("tracker-example"))
    }

    @Test fun svgDataIsAllowed() {
        val b64 = Base64.getEncoder().encodeToString(svg.toByteArray())
        val out = scan("<img src=\"data:image/svg+xml;base64,$b64\">", source = null)
        assertTrue(imgs(out.html).single().attr("src").startsWith("data:image/svg+xml;base64,"))
    }

    @Test fun svgDataPercentCoded() {
        val out = scan("<img src=\"data:image/svg+xml,%3Csvg xmlns='x'%3E%3C/svg%3E\">", source = null)
        assertTrue(imgs(out.html).single().attr("src").startsWith("data:image/svg+xml;base64,"))
    }

    @Test fun wrongDataTypeIsCorrected() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val out = scan("<img src=\"data:image/jpeg;base64,${Base64.getEncoder().encodeToString(png)}\">", source = null)
        assertTrue(imgs(out.html).single().attr("src").startsWith("data:image/png;base64,"))
    }

    @Test fun unusableDataBecomesPlaceholder() {
        val out = scan("<img src=\"data:image/png;base64,${Base64.getEncoder().encodeToString("nope".toByteArray())}\" alt=\"Bild\">")
        assertTrue(imgs(out.html).isEmpty())
        assertEquals("Bild", Jsoup.parseBodyFragment(out.html).select("span.prudii-nopic").single().text())
    }

    @Test fun htmlAsSvgDataIsRefused() {
        val b64 = Base64.getEncoder().encodeToString("<html><svg><script>1</script></svg></html>".toByteArray())
        val out = scan("<img src=\"data:image/svg+xml;base64,$b64\">", source = null)
        assertFalse(out.html.contains("data:"))
    }

    @Test fun obfuscatedDataSchemeIsDropped() {
        val b64 = Base64.getEncoder().encodeToString(svg.toByteArray())
        val out = scan("<img src=\"da ta:image/svg+xml;base64,$b64\">", source = null)
        assertFalse(out.html.contains("base64"))
    }

    @Test fun openImgAtTheEndGetsPlaceholder() {
        val out = scan("<p>t</p><img src=\"data:image/png;base64,iVBOR")
        assertTrue(out.html.contains("prudii-nopic"))
        assertEquals(1, out.missing.size)
    }

    @Test fun withoutSourceCidStaysAndSrclessImgBecomesAlt() {
        val out = scan("<img src=\"cid:a\"><img src=\"blob:x\" alt=\"Name.png\"><img src=\"blob:y\">", source = null)
        assertEquals("cid:a", imgs(out.html).single().attr("src"))
        assertTrue(out.html.contains("Name.png"))
    }

    @Test fun cidBackgroundGoesThroughSource() {
        val out = scan("<table background=\"cid:bg\"><tr><td style=\"background:url(cid:bg2)\">x</td></tr></table>", source = Source(mapOf("cid:bg" to "https://inline.test/3?b", "cid:bg2" to "https://inline.test/4?b")))
        assertTrue(out.html.contains("https://inline.test/3?b"))
        assertTrue(out.html.contains("https://inline.test/4?b"))
    }
}
