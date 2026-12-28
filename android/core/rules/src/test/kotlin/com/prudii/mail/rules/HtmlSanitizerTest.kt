package com.prudii.mail.rules

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {
    private fun clean(html: String, remote: Boolean = false) = HtmlSanitizer.clean(html, remote)
    private fun scan(html: String, remote: Boolean = false) = HtmlSanitizer.scan(html, remote)
    private fun text(html: String) = Jsoup.parseBodyFragment(html).body().text()

    @Test
    fun styleEscapeCannotCloseTheElement() {
        val out = clean("<style>p { color: red } \\3c /style><img src=//a.example.test/x.png></style><p>hi</p>")
        val doc = Jsoup.parseBodyFragment(out)
        assertTrue(doc.select("img").isEmpty())
        val again = Jsoup.parse("<html><head>" + out + "</head><body></body></html>")
        assertTrue(again.select("img").isEmpty())
    }

    @Test
    fun noCode() {
        val inputs = listOf(
            "<script>alert(1)</script>",
            "<img src=\"cid:a\" onerror=\"alert(1)\">",
            "<a href=\"javascript:alert(1)\">x</a>",
            "<a href=\"java\tscript:alert(1)\">x</a>",
            "<a href=\"&#106;avascript:alert(1)\">x</a>",
            "<a href=\" JaVa\nScRiPt:alert(1)\">x</a>",
            "<form action=\"https://a.example.test\"><input name=x><button>Go</button></form>",
            "<iframe src=\"https://a.example.test\"></iframe>",
            "<object data=\"https://a.example.test\"></object><embed src=\"https://a.example.test\">",
            "<svg><script>alert(1)</script><a xlink:href=\"javascript:1\">z</a></svg>",
            "<meta http-equiv=\"refresh\" content=\"0;url=https://a.example.test\">",
            "<base href=\"https://a.example.test/\">",
            "<link rel=\"stylesheet\" href=\"https://a.example.test/x.css\">",
        )
        for (input in inputs) {
            val raw = clean("<p>Hello</p>$input<p>World</p>", true)
            val out = raw.lowercase()
            for (bad in listOf("<script", "onerror", "javascript", "<form", "<iframe", "<object", "<embed", "<svg", "<meta", "<base", "<link", "<input")) {
                assertFalse("$bad in output of $input: $out", out.contains(bad))
            }
            assertTrue(out, text(raw).contains("Hello") && text(raw).contains("World"))
        }
        assertTrue(text(clean("<form><p>Visible</p></form>")).contains("Visible"))
        assertFalse(clean("<a href=\"java\tscript:alert(1)\">x</a>").contains("href"))
    }

    @Test
    fun linksKeepOnlySafeSchemes() {
        val out = clean(
            "<a href=\"https://a.example.test/x\">1</a><a href=\"http://a.example.test\">2</a>" +
                "<a href=\"mailto:a@example.test\">3</a><a href=\"tel:+4912345\">4</a>" +
                "<a href=\"file:///etc/x\">5</a><a href=\"intent://x\">6</a><a href=\"data:text/html,x\">7</a>",
        )
        val hrefs = Jsoup.parseBodyFragment(out).select("a").map { it.attr("href") }
        assertEquals(listOf("https://a.example.test/x", "http://a.example.test", "mailto:a@example.test", "tel:+4912345", "", "", ""), hrefs)
    }

    @Test
    fun noRequests() {
        val remote = "https://cdn.halde-shop.example/p.png"
        val inputs = listOf(
            "<img src=\"$remote\" width=\"100\" height=\"50\">",
            "<img src=\"cid:x\" srcset=\"$remote 1x, $remote 2x\">",
            "<table><tr><td background=\"$remote\">x</td></tr></table>",
            "<table><tr><td style=\"background-image: url('$remote')\">x</td></tr></table>",
            "<table><tr><td style=\"background: u\\72l($remote)\">x</td></tr></table>",
            "<style>.a { background: url($remote) } @import url($remote); @import \"$remote\";</style><p class=a>x</p>",
            "<video poster=\"$remote\"><source src=\"$remote\"></video>",
            "<picture><source srcset=\"$remote\"><img src=\"cid:y\"></picture>",
            "<p style=\"background:image-set('$remote' 1x)\">x</p>",
        )
        for (input in inputs) {
            val res = scan("<p>Text</p>$input", false)
            assertFalse("$input -> ${res.html}", res.html.contains("halde-shop.example"))
            assertTrue(res.remoteImages.isEmpty())
        }
        assertEquals(1, scan("<img src=\"$remote\" width=\"100\" height=\"50\">").heldBack)
        assertEquals(1, scan("<table><tr><td style=\"background-image: url('$remote')\">x</td></tr></table>").heldBack)
        assertEquals(1, scan("<table><tr><td background=\"$remote\">x</td></tr></table>").heldBack)
        assertEquals(0, scan("<p>Hello</p><img src=\"cid:x\"><img src=\"data:image/gif;base64,R0lGODlhAQABAAAAACw=\" width=\"20\" height=\"20\">").heldBack)
    }

    @Test
    fun remoteImagesAreListedWhenAllowed() {
        val a = "https://cdn.halde-shop.example/a.png"
        val b = "https://cdn.halde-shop.example/b.png"
        val res = scan(
            "<img src=\"$a\" width=\"100\" height=\"50\"><img src=\"http://cdn.halde-shop.example/c.png\">" +
                "<table><tr><td style=\"background-image: url('$b')\">x</td></tr></table><img src=\"cid:x\">",
            true,
        )
        assertEquals(setOf(a, b, "https://cdn.halde-shop.example/c.png"), res.remoteImages)
        assertTrue(res.html.contains("src=\"$a\""))
        assertFalse(res.html.contains("http://"))
        assertEquals(0, res.heldBack)
        assertTrue(res.html.contains("src=\"cid:x\""))
    }

    @Test
    fun showTrackedLetsOnlyVisiblePicturesThrough() {
        val html = "<img src=\"https://x.example.test/o.gif\" width=\"1\" height=\"1\">" +
            "<img src=\"https://x.example.test/h.png\" style=\"display:none\" width=\"10\">" +
            "<img src=\"https://click.sendgrid.net/img.png\" width=\"200\" height=\"80\">" +
            "<img src=\"https://img.halde-shop.example/hero.jpg\" width=\"200\" height=\"80\">"
        val held = HtmlSanitizer.scan(html, true)
        assertEquals(listOf(TrackerType.PIXEL, TrackerType.HIDDEN, TrackerType.TRACKING_DOMAIN, TrackerType.TRACKING_DOMAIN), held.trackers.map { it.type })
        assertTrue(held.remoteImages.isEmpty())
        val shown = HtmlSanitizer.scan(html, true, showTracked = true)
        assertEquals(listOf(TrackerType.PIXEL, TrackerType.HIDDEN), shown.trackers.map { it.type })
        assertFalse(shown.html.contains("o.gif"))
        assertFalse(shown.html.contains("h.png"))
        assertTrue(shown.html.contains("sendgrid.net/img.png"))
        assertTrue(shown.html.contains("img.halde-shop.example/hero.jpg"))
        assertEquals(setOf("https://click.sendgrid.net/img.png", "https://img.halde-shop.example/hero.jpg"), shown.remoteImages.toSet())
    }

    @Test
    fun showTrackedDoesNotOpenTheDoorWhenPicturesAreOff() {
        val res = HtmlSanitizer.scan("<img src=\"https://img.halde-shop.example/hero.jpg\" width=\"200\" height=\"80\">", false, showTracked = true)
        assertTrue(res.remoteImages.isEmpty())
        assertFalse(res.html.contains("halde-shop"))
        assertEquals(1, res.heldBack)
    }

    @Test
    fun trackersAlways() {
        val html = "<p>Hi</p><img src=\"https://x.example.test/o.gif\" width=\"1\" height=\"1\">" +
            "<img src=\"https://x.example.test/h.png\" style=\"display:none\" width=\"10\">" +
            "<img src=\"https://click.sendgrid.net/img.png\" width=\"200\" height=\"80\">" +
            "<img src=\"https://cdn.halde-shop.example/real.png\" width=\"200\" height=\"80\">"
        for (remote in listOf(false, true)) {
            val res = scan(html, remote)
            assertFalse(res.html.contains("o.gif"))
            assertFalse(res.html.contains("h.png"))
            assertFalse(res.html.contains("sendgrid"))
            assertEquals(listOf(TrackerType.PIXEL, TrackerType.HIDDEN, TrackerType.TRACKING_DOMAIN), res.trackers.map { it.type })
            assertEquals("SendGrid", res.trackers[2].company)
            assertEquals("click.sendgrid.net", res.trackers[2].domain)
            assertEquals("x.example.test", res.trackers[0].domain)
        }
        assertEquals(setOf("https://cdn.halde-shop.example/real.png"), scan(html, true).remoteImages)
        assertEquals(1, scan(html, false).heldBack)
    }

    @Test
    fun desktopCases() {
        val keeps = clean("<img src=\"cid:logo@x\"><img src=\"blob:null/1\" alt=\"image001.png\">")
        assertTrue(keeps.contains("src=\"cid:logo@x\""))
        val formatted = clean("<p onclick=\"alert(1)\">Hi <b>there</b></p><script>alert(2)</script>")
        assertFalse(formatted.contains("script") || formatted.contains("onclick"))
        assertTrue(formatted.contains("<b>there</b>"))
        val pixel = scan("<p>Text</p><img src=\"https://tracker.example.com/o.gif\" width=\"1\" height=\"1\">", true)
        assertEquals(listOf(TrackerType.PIXEL), pixel.trackers.map { it.type })
        assertFalse(pixel.html.contains("o.gif"))
        assertEquals(listOf(TrackerType.TRACKING_DOMAIN), scan("<img src=\"https://click.sendgrid.net/img.png\" width=\"200\" height=\"80\">").trackers.map { it.type })
        // a hero image on a tracking prefix is blocked even when pictures are allowed
        val hero = "<img src=\"https://img.halde-shop.example/hero.jpg\" width=\"600\" height=\"300\">"
        val pixel2 = "<img src=\"https://open.halde-shop.example/o.gif\" width=\"1\" height=\"1\">"
        assertEquals(listOf(TrackerType.TRACKING_DOMAIN, TrackerType.PIXEL), scan(hero + pixel2, true).trackers.map { it.type })
        // a lone pixel is no held-back content; data urls and #default#VML load nothing
        assertEquals(0, scan("<p>Hallo</p>$pixel2").heldBack)
        val outlook = "<style>v\\:* { behavior: url(#default#VML); }</style><table><tr><td style=\"background: url(data:image/gif;base64,R0lGODlhAQABAAAAACw=)\">x</td></tr></table><p>Hallo Anna</p>"
        assertEquals(0, scan(outlook).heldBack)
        // the mail's own dark variant must never apply
        val css = Jsoup.parseBodyFragment(
            clean(
                "<style>@media (prefers-color-scheme: dark) { body { color: #fff !important } }" +
                    "@media screen and (prefers-color-scheme:LIGHT) { .logo { display: block } }</style><p>Hallo</p>",
            ),
        ).select("style").first()!!.data()
        assertFalse(css.contains("prefers-color-scheme", ignoreCase = true))
        assertTrue(css.contains("@media (max-width: -1px) { body { color: #fff !important } }"))
        assertTrue(css.contains("@media screen and (min-width: 0px) { .logo { display: block } }"))
    }

    @Test
    fun huge() {
        val deep = "<div>".repeat(5000) + "text" + "</div>".repeat(5000)
        val filler = "<p>Hello <b>x</b> <img src=\"https://a.example.test/i.png\" width=\"5\"></p>"
        val big = (deep + filler.repeat(10_000)).take(512 * 1024) + "<div><a href=\"https://a"
        val start = System.nanoTime()
        val res = scan(big, true)
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue("took $seconds s", seconds <= 5)
        assertTrue(res.html.isNotEmpty())
        val tooBig = scan("<p>x</p>".repeat(200_000), false)
        assertTrue(tooBig.html.length <= 600 * 1024)
    }

    @Test
    fun layoutStays() {
        val html = "<style>.btn { color: #fff; background: #036 }</style>" +
            "<table width=\"600\" bgcolor=\"#eeeeee\" cellpadding=\"0\" align=\"center\"><tbody><tr><td class=\"btn\" colspan=\"2\" style=\"color:#333;padding:4px\" valign=\"top\">Hi</td></tr></tbody></table>"
        val doc = Jsoup.parseBodyFragment(clean(html))
        val table = doc.select("table").first()!!
        assertEquals("600", table.attr("width"))
        assertEquals("#eeeeee", table.attr("bgcolor"))
        val td = doc.select("td.btn").first()!!
        assertEquals("color:#333;padding:4px", td.attr("style"))
        assertEquals("2", td.attr("colspan"))
        assertTrue(doc.select("style").first()!!.data().contains(".btn { color: #fff; background: #036 }"))
    }

    @Test
    fun brokenInputDoesNotThrow() {
        for (input in listOf("", "<", "<<<>>>", "<img src=", "<a href=\"", "\u0000<p>\uFFFF", "<style>", "<td style=\"background:url(")) {
            clean(input, true)
        }
    }
}
