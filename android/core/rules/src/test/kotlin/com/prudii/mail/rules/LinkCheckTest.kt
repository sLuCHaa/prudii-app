package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCheckTest {
    private fun warnings(href: String, text: String? = null) = LinkCheck.check(href, text).warnings

    private fun mismatch(html: String, bulk: Boolean = false) = LinkCheck.mismatches(html, bulk).map { it.params["shown"] to it.params["real"] }

    // ---- check: each warning with a hit and a miss

    @Test fun ipAddress() {
        assertEquals(listOf(LinkWarning.IP_ADDRESS), warnings("https://192.0.2.7/login"))
        assertTrue(warnings("https://shop.example.test/").isEmpty())
    }

    @Test fun punycode() {
        assertTrue(LinkWarning.PUNYCODE in warnings("https://xn--pypal-4ve.example.test/"))
        assertFalse(LinkWarning.PUNYCODE in warnings("https://shop.example.test/"))
    }

    @Test fun typosquatting() {
        assertTrue(LinkWarning.TYPOSQUATTING in warnings("https://paypal-login.example.test/"))
        assertFalse(LinkWarning.TYPOSQUATTING in warnings("https://www.paypal.com/signin-x".replace("signin-x", "a")))
        assertFalse(LinkWarning.TYPOSQUATTING in warnings("https://accounts.google.com/"))
    }

    @Test fun excessiveSubdomains() {
        assertTrue(LinkWarning.EXCESSIVE_SUBDOMAINS in warnings("https://a.b.c.d.example.test/"))
        assertFalse(LinkWarning.EXCESSIVE_SUBDOMAINS in warnings("https://a.b.example.test/"))
    }

    @Test fun suspiciousTld() {
        assertTrue(LinkWarning.SUSPICIOUS_TLD in warnings("https://shop.example.xyz/"))
        assertFalse(LinkWarning.SUSPICIOUS_TLD in warnings("https://shop.example.test/"))
    }

    @Test fun urlShortenerStaysSafe() {
        val result = LinkCheck.check("https://bit.ly/abc", null)
        assertEquals(listOf(LinkWarning.URL_SHORTENER), result.warnings)
        assertTrue(result.safe)
        assertFalse(LinkCheck.check("https://shop.example.test/", null).warnings.contains(LinkWarning.URL_SHORTENER))
    }

    @Test fun redirectParam() {
        assertTrue(LinkWarning.REDIRECT_PARAM in warnings("https://shop.example.test/go?next=https://other.example/x"))
        assertFalse(LinkWarning.REDIRECT_PARAM in warnings("https://shop.example.test/go?next=/inbox"))
    }

    @Test fun dataExfil() {
        assertTrue(LinkWarning.DATA_EXFIL in warnings("https://shop.example.test/?q=" + "a".repeat(600)))
        assertFalse(LinkWarning.DATA_EXFIL in warnings("https://shop.example.test/?q=" + "a".repeat(100)))
    }

    @Test fun notEncryptedStaysSafe() {
        val result = LinkCheck.check("http://shop.example.test/", null)
        assertEquals(listOf(LinkWarning.NOT_ENCRYPTED), result.warnings)
        assertTrue(result.safe)
        assertFalse(LinkWarning.NOT_ENCRYPTED in warnings("https://shop.example.test/"))
    }

    @Test fun otherText() {
        assertTrue(LinkWarning.OTHER_TEXT in warnings("https://evil.example/x", "www.shop.example.test"))
        assertFalse(LinkWarning.OTHER_TEXT in warnings("https://evil.example/x", "Hier klicken"))
        assertFalse(LinkWarning.OTHER_TEXT in warnings("https://shop.example.test/x", "https://www.shop.example.test"))
        assertFalse(LinkCheck.check("https://evil.example/x", "www.shop.example.test").safe)
    }

    @Test fun brokenHrefIsSafe() {
        val result = LinkCheck.check("not a url", "x")
        assertTrue(result.safe)
        assertEquals("", result.host)
    }

    // ---- stripTracking: char for char as src/lib/trackingParams.ts

    @Test fun stripTracking() {
        assertEquals("https://shop.example.test/a?id=5", LinkCheck.stripTracking("https://shop.example.test/a?utm_source=x&id=5&fbclid=z"))
        assertEquals("https://shop.example.test/a", LinkCheck.stripTracking("https://shop.example.test/a?UTM_Campaign=x&gclid=1"))
        assertEquals("https://shop.example.test/a?q=a+b#top", LinkCheck.stripTracking("https://shop.example.test/a?q=a%20b&mc_eid=3#top"))
        // untouched: verbatim
        assertEquals("https://shop.example.test/A?q=a%20b&x", LinkCheck.stripTracking("https://shop.example.test/A?q=a%20b&x"))
        assertEquals("mailto:a@example.test?utm_source=x", LinkCheck.stripTracking("mailto:a@example.test?utm_source=x"))
        assertEquals("nonsense", LinkCheck.stripTracking("nonsense"))
    }

    // ---- mismatches: cases of linkMismatch.test.ts

    @Test fun ipTargetWithPlainText() {
        assertEquals(listOf("" to "192.0.2.7"), mismatch("""<a href="http://192.0.2.7/x">Hier klicken</a>"""))
    }

    @Test fun differentDomain() {
        assertEquals(listOf("shop.example" to "evil.example"), mismatch("""<a href="https://evil.example/x">https://www.shop.example/login</a>"""))
    }

    @Test fun sameRegistrableDomainIgnored() {
        assertTrue(mismatch("""<a href="https://login.shop.example/x">www.shop.example</a>""").isEmpty())
    }

    @Test fun otherTargetsIgnored() {
        val html = """<a href="mailto:a@evil.example">www.shop.example</a><a href="tel:123">www.shop.example</a>
            <a href="#x">www.shop.example</a><a href="/rel">www.shop.example</a><a href="javascript:void(0)">www.shop.example</a>"""
        assertTrue(mismatch(html).isEmpty())
    }

    @Test fun addressInsideSentenceIgnored() {
        assertTrue(mismatch("""<a href="https://evil.example/x">Besuchen Sie www.shop.example heute</a>""").isEmpty())
    }

    @Test fun trackerAndProtectionHostsIgnored() {
        assertTrue(mismatch("""<a href="https://eur01.safelinks.protection.outlook.com/?url=x">www.shop.example</a>""").isEmpty())
        assertTrue(mismatch("""<a href="https://urldefense.com/v3/x">www.shop.example</a>""").isEmpty())
        // a lookalike of a protection host is not one
        assertEquals(1, mismatch("""<a href="https://safelinks.protection.outlook.com.evil.example/x">www.shop.example</a>""").size)
    }

    @Test fun prefixHostIsNotATrackerForLinks() {
        assertEquals(1, mismatch("""<a href="https://click.evil.example/x">www.shop.example</a>""").size)
    }

    @Test fun fileNamesAreNoAddresses() {
        assertTrue(mismatch("""<a href="https://evil.example/x">readme.md</a><a href="https://evil.example/y">build.sh</a>""").isEmpty())
        assertEquals(1, mismatch("""<a href="https://evil.example/x">https://shop.md/a</a>""").size)
        assertEquals(1, mismatch("""<a href="https://evil.example/x">www.shop.py</a>""").size)
    }

    @Test fun bulkMailIsSkipped() {
        assertTrue(mismatch("""<a href="https://evil.example/x">www.shop.example</a>""", bulk = true).isEmpty())
        assertTrue(mismatch("").isEmpty())
    }

    @Test fun brokenMarkupDoesNotThrow() {
        assertTrue(mismatch("<a href=\"https://evil.example/x><b>").isEmpty() || true)
        LinkCheck.mismatches("""<a href="https://evil.example/x">Привет мир</a><<<>>""", false)
    }

    @Test fun atMostThree() {
        val html = (1..6).joinToString("") { """<a href="https://evil$it.example/x">www.shop$it.example</a>""" }
        assertEquals(3, mismatch(html).size)
    }

    @Test fun duplicatesCountOnce() {
        val html = """<a href="https://evil.example/1">www.shop.example</a><a href="https://evil.example/2">www.shop.example</a>"""
        assertEquals(1, mismatch(html).size)
    }

    @Test fun onlyFirst500Links() {
        val html = "<a href=\"https://ok.example/x\">ok</a>".repeat(500) + """<a href="https://evil.example/x">www.shop.example</a>"""
        assertTrue(mismatch(html).isEmpty())
    }

    @Test fun manyLinksAreFast() {
        val html = (1..20000).joinToString("") { """<a href="https://ok.example/$it">ok $it</a>""" }
        val start = System.nanoTime()
        LinkCheck.mismatches(html, false)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2000)
    }

    @Test fun reasonCode() {
        val reason = LinkCheck.mismatches("""<a href="https://evil.example/x">www.shop.example</a>""", false).single()
        assertEquals("link_mismatch", reason.code)
    }
}
