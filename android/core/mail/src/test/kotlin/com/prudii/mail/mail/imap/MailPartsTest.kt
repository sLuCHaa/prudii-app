package com.prudii.mail.mail.imap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MailPartsTest {
    @Test
    fun htmlOnlyGetsText() {
        val html = "<html><head><title>T</title><style>p { color: red }</style></head>" +
            "<body><script>alert('x')</script><!-- note --><p>Hello &amp; <b>welcome</b></p>" +
            "<p>Second&nbsp;line &#252;&#x20AC;</p></body></html>"
        val text = htmlToText(html)
        assertEquals("Hello & welcome\nSecond line \u00fc\u20ac", text)
        assertFalse("<" in text || "color" in text || "alert" in text)
    }

    @Test
    fun numericEntitiesAreDecodedEverywhere() {
        assertEquals("a\nb \u00fc&#zz; &unknown;", decodeHtmlEntities("a&#10;b &#xFC;&#zz; &unknown;"))
        // One pass: an escaped entity stays an entity.
        assertEquals("&#10;", decodeHtmlEntities("&amp;#10;"))
    }

    @Test
    fun quotedPrintableAndCharset() {
        val part = TextPart("1", "QUOTED-PRINTABLE", "ISO-8859-1")
        assertEquals("Gr\u00fc\u00dfe", decodeText("Gr=FC=DFe".toByteArray(), part, cut = false))
    }

    @Test
    fun base64CutInTheMiddle() {
        val whole = java.util.Base64.getMimeEncoder().encodeToString("Hello world, how are you".toByteArray())
        val part = TextPart("1", "base64", "utf-8")
        // 26 characters hold 24 whole ones: 18 bytes.
        assertEquals("Hello world, how a", decodeText(whole.take(26).toByteArray(), part, cut = true))
    }

    @Test
    fun unknownCharsetStillReads() {
        val part = TextPart("1", "7bit", "x-no-such-set")
        assertEquals("plain words", decodeText("plain words".toByteArray(), part, cut = false))
    }

    @Test
    fun aCutInsideACharacterLeavesNoJunk() {
        val bytes = "ab\u00fc".toByteArray(Charsets.UTF_8).copyOf(3) // the last character is half
        assertEquals("ab", decodeText(bytes, TextPart("1", null, "utf-8"), cut = true))
    }

    @Test
    fun partWithoutNameGetsOne() {
        assertEquals("a.pdf", attachmentName("a.pdf", "application", "pdf"))
        assertEquals("attachment.png", attachmentName("", "image", "png"))
        assertEquals("attachment", attachmentName("", "application", "octet-stream"))
        assertEquals("attachment", attachmentName("", "image", "x-weird/type"))
    }
}
