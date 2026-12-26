package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SignatureHtmlTest {
    private fun ok(bytes: ByteArray): SignatureImport {
        val r = importSignature(bytes)
        if (r !is SignatureResult.Ok) fail("expected Ok but was $r")
        return (r as SignatureResult.Ok).import
    }

    @Test
    fun outlook_windows1252_keeps_umlauts() {
        val html = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"></head>" +
            "<body><p>Grüße aus Köln</p></body></html>"
        val imp = ok(html.toByteArray(charset("windows-1252")))
        assertTrue(imp.text, imp.text.contains("Grüße aus Köln"))
        assertTrue(imp.html.contains("Grüße"))
    }

    @Test
    fun windows1252_without_meta_falls_back() {
        val imp = ok("<p>Grüße</p>".toByteArray(charset("windows-1252")))
        assertTrue(imp.text.contains("Grüße"))
    }

    @Test
    fun relative_images_are_counted_and_removed() {
        val html = "<p>Hi</p><img src=\"logo.png\"><img src=\"file:///x/y.png\"><img src=\"cid:abc\">" +
            "<img src=\"https://example.com/a.png\"><img src=\"data:image/png;base64,iVBORw0KGgo=\">"
        val imp = ok(html.toByteArray())
        assertEquals(3, imp.missingImages)
        assertFalse(imp.html.contains("logo.png"))
        assertFalse(imp.html.contains("file:"))
        assertTrue(imp.html.contains("https://example.com/a.png"))
        assertTrue(imp.html.contains("data:image/png"))
    }

    @Test
    fun style_block_becomes_inline() {
        val html = "<style>.n{color:red} p{margin:0}</style><p class=\"n\" style=\"margin:4px\">Hi</p>"
        val imp = ok(html.toByteArray())
        assertFalse(imp.html.contains("<style"))
        assertTrue(imp.html, imp.html.contains("color:red"))
        // the existing attribute comes last and so wins
        assertTrue(imp.html, imp.html.indexOf("margin:0") < imp.html.indexOf("margin:4px"))
    }

    @Test
    fun script_and_event_handlers_are_removed() {
        val html = "<p onclick=\"x()\">Hi</p><script>alert(1)</script><img src=\"https://example.com/a.png\" onerror=\"x()\">"
        val imp = ok(html.toByteArray())
        assertFalse(imp.html.contains("script"))
        assertFalse(imp.html.contains("alert"))
        assertFalse(imp.html.contains("onclick"))
        assertFalse(imp.html.contains("onerror"))
    }

    @Test
    fun plain_text_file_becomes_paragraphs() {
        val imp = ok("Line one\nline two\n\nSecond 1 < 2 & more".toByteArray())
        assertTrue(imp.html, imp.html.contains("<p>Line one<br>line two</p>"))
        assertTrue(imp.html, imp.html.contains("1 &lt; 2 &amp;"))
        assertTrue(imp.text.contains("Second 1 < 2 & more"))
    }

    @Test
    fun empty_file_is_Empty() {
        assertEquals(SignatureResult.Empty, importSignature(ByteArray(0)))
        assertEquals(SignatureResult.Empty, importSignature("  \n ".toByteArray()))
        assertEquals(SignatureResult.Empty, importSignature("<html><body><script>x</script></body></html>".toByteArray()))
    }

    @Test
    fun over_limit_is_TooLarge() {
        assertEquals(SignatureResult.TooLarge, importSignature(ByteArray(1024 * 1024 + 1) { 'a'.code.toByte() }))
        val big = "<p>" + "a".repeat(600 * 1024) + "</p>"
        assertEquals(SignatureResult.TooLarge, importSignature(big.toByteArray()))
    }

    @Test
    fun plainSignatureIsEscapedAndKeepsItsLines() {
        assertEquals("A &lt;b&gt;<br>C", plainSignatureHtml("A <b>\nC"))
        assertEquals("A<br>C", plainSignatureHtml("  A\r\nC \n"))
    }
}
