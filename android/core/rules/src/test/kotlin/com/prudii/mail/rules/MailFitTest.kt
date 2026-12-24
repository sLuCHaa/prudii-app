package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailFitTest {
    private fun fit(html: String) = MailFit.fit(html)

    @Test fun fixedWidthBecomesTheLargest() {
        assertEquals("<div style=\"width:100%;max-width:600px;color:red\">x</div>", fit("<div style=\"width: 600px;color:red\">x</div>").html)
        assertTrue(fit("<table width=\"600\"><tbody><tr><td>x</td></tr></tbody></table>").html.contains("style=\"width:100%;max-width:600px;\""))
        assertEquals("<div style=\"color:red;min-width:0\">x</div>", fit("<div style=\"color:red;min-width:640px\">x</div>").html)
    }

    @Test fun smallWidthsAndLimitsStay() {
        for (html in listOf(
            "<div style=\"width:200px\">x</div>", "<div style=\"max-width:600px\">x</div>", "<div style=\"border-width:600px\">x</div>",
            "<table width=\"100%\"><tbody><tr><td width=\"400\">x</td></tr></tbody></table>",
        )) assertEquals(html, fit(html).html)
    }

    @Test fun styleSheetKeepsItsConditions() {
        val css = fit("<style>@media (min-width:600px){.a{width:500px}} .b{min-width:600px!important}</style>x").html
        assertTrue(css, css.contains("(min-width:600px){.a{width:100%;max-width:500px}}"))
        assertTrue(css, css.contains(".b{min-width:0 !important}"))
    }

    @Test fun longWordsMayBreak() {
        val html = fit("<p>https://shop.example.test/aktionen/winter?kampagne=2026-advent</p>").html
        assertTrue(html, html.contains("<wbr>"))
        assertEquals("<p>https://shop.example.test/aktionen/winter?kampagne=2026-advent</p>", html.replace("<wbr>", ""))
        assertEquals("<p>Donaudampfschifffahrt</p>", fit("<p>Donaudampfschifffahrt</p>").html)
    }

    private fun dark(html: String) = fit(html).darkHtml

    @Test fun paleGroundTurnsDarkAndTextLight() {
        val html = dark("<div style=\"background:#ffffff;color:#333333\">x</div>")
        assertTrue(html, html.contains("background-color:var(--prudii-ground,#1d1d20)!important;color:#cccccc!important;"))
        val pale = MailDark.dark(0xFEF3C7)
        assertTrue(MailDark.contrast(pale, 0xFFFFFF) > 7)
        // Black text on a pale ground, from a rule of the mail.
        assertTrue(dark("<style>.a{background:#eee;color:#000}</style><p class=\"a\">x</p>").contains("<p class=\"a\" style=\"background-color:"))
    }

    @Test fun brandAndDarkMailStay() {
        for (html in listOf(
            "<div style=\"background:#e4572e;color:#ffffff\">x</div>", "<div style=\"background:#facc15;color:#111111\">x</div>",
            "<div style=\"background:#0f172a;color:#e2e8f0\">x</div>", "<img src=\"data:image/png;base64,AA\">",
        )) assertEquals(html, dark(html))
    }

    @Test fun textIsReadableOnEveryGround() {
        val colours = listOf(0x000000, 0xFFFFFF, 0x333333, 0x888888, 0x1D4ED8, 0xB91C1C, 0x0B6E4F, 0xFACC15, 0xF3F4F6, 0xDCFCE7)
        for (ground in colours) for (text in colours) {
            val shown = MailDark.dark(ground)
            assertTrue("${text.toString(16)} on ${ground.toString(16)}", MailDark.contrast(MailDark.readable(text, shown), shown) >= 4.5)
        }
    }

    @Test fun lightBoxInADarkMail() {
        val html = dark("<div style=\"background:#000;color:#fff\"><div style=\"background:#fff;color:#000\">x</div></div>")
        assertTrue(html, html.startsWith("<div style=\"background:#000;color:#fff\"><div style=\"background:#fff;color:#000;background-color:"))
    }

    @Test fun partWithAPictureBehindStaysAsSent() {
        val html = "<div style=\"background:url(cid:a);color:#111111\">x</div>"
        assertEquals(html, dark(html))
    }

    @Test fun linesAndLinks() {
        assertFalse(dark("<div style=\"border:1px solid #e5e7eb\">x</div>").contains("#e5e7eb"))
        assertTrue(dark("<a href=\"https://example.test/\">x</a>").contains("color:#"))
        assertFalse(dark("<style>.a{border-top:1px solid #ffffff}</style>x").contains("#ffffff"))
    }

    @Test fun colours() {
        assertEquals(0xAABBCC, MailDark.colour("#abc"))
        assertEquals(0x102030, MailDark.colour("url(x) rgba(16,32,48,1) no-repeat"))
        assertNull(MailDark.colour("url(white.png)"))
        assertNull(MailDark.colour("transparent"))
        assertNull(MailDark.colour("rgba(0,0,0,.2)"))
    }

    @Test fun deepMailDoesNotCrash() {
        fit("<div style=\"background:#000\">".repeat(5_000) + "x")
    }

    @Test fun groundOfTheBodySurvives() {
        val html = HtmlSanitizer.clean("<html><body bgcolor=\"#101014\" text=\"#eeeeee\"><p>x</p></body></html>", false)
        assertEquals("<div class=\"prudii-body\" style=\"background-color:#101014;color:#eeeeee;\"><p>x</p></div>", html)
        assertTrue(fit(html).darkHtml.contains(html.substringBefore("<p>")))
        // The body goes the same way through the filter as everything else.
        assertFalse(HtmlSanitizer.clean("<body style=\"background:url(https://pics.example.test/a.png)\">x", false).contains("https"))
    }
}
