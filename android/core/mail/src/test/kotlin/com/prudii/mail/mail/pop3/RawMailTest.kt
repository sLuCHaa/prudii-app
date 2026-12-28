package com.prudii.mail.mail.pop3

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawMailTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = Instant.parse("2027-01-15T08:00:00Z").toEpochMilli()

    private fun parse(source: String, charset: java.nio.charset.Charset = Charsets.US_ASCII) =
        parseRawMail(tmp.newFile().also { it.writeBytes(source.toByteArray(charset)) }, "id-1", now)

    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun parses() {
        val text = parse(
            "From: Anna Test <anna@example.test>\r\nTo: bob@example.test, Cy <cy@example.test>\r\nSubject: Hallo\r\n" +
                "Message-ID: <m1@example.test>\r\nDate: Tue, 1 Dec 2026 10:00:00 +0000\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\nHello world\r\n",
        )
        assertEquals("id-1", text.remoteId)
        assertEquals("Hallo", text.subject)
        assertEquals("Anna Test", text.fromName)
        assertEquals("anna@example.test", text.fromAddress)
        assertEquals("bob@example.test, cy@example.test", text.recipients)
        assertEquals("<m1@example.test>", text.messageId)
        assertEquals(at("2026-12-01T10:00:00Z"), text.receivedAt)
        assertFalse(text.flags.read)
        assertFalse(text.flags.starred)
        assertEquals("Hello world", text.text.trim())
        assertNull(text.html)
        assertTrue(text.attachments.isEmpty())
    }

    /** The mail of the IMAP test `sections`: alternative text, a picture shown by cid:, a PDF. */
    private fun sectionsMail(html: String = "<img src=\"cid:logo1@example.test\">", extra: String = "") =
        "From: a@example.test\r\nSubject: s\r\n$extra" +
            "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n" +
            "--m\r\nContent-Type: multipart/related; boundary=\"r\"\r\n\r\n" +
            "--r\r\nContent-Type: multipart/alternative; boundary=\"a\"\r\n\r\n" +
            "--a\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nhi\r\n" +
            "--a\r\nContent-Type: text/html; charset=utf-8\r\n\r\n$html\r\n--a--\r\n" +
            "--r\r\nContent-Type: image/png; name=\"logo.png\"\r\nContent-ID: <logo1@example.test>\r\n" +
            "Content-Disposition: inline; filename=\"logo.png\"\r\nContent-Transfer-Encoding: base64\r\n\r\nQUJD\r\n--r--\r\n" +
            "--m\r\nContent-Type: application/pdf; name=\"a.pdf\"\r\n" +
            "Content-Disposition: attachment; filename=\"a.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nQUJDREVGRw==\r\n--m--\r\n"

    @Test fun partWithOnlyAContentIdHasAName() {
        val mail = parse(
            "From: a@example.test\r\nSubject: s\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n" +
                "--m\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nhi\r\n" +
                "--m\r\nContent-Type: image/png\r\nContent-ID: <pic1@example.test>\r\nContent-Transfer-Encoding: base64\r\n\r\nQUJD\r\n--m--\r\n",
        )
        assertEquals(listOf("attachment.png"), mail.attachments.map { it.name })
        assertEquals("pic1@example.test", mail.attachments.single().contentId)
    }

    @Test fun pop3Parts() {
        val mail = parse(sectionsMail())
        assertEquals(listOf("a.pdf"), mail.attachments.map { it.name })
        assertEquals("application/pdf", mail.attachments.single().mime)
        assertEquals(listOf("logo.png"), mail.inlineParts.map { it.name })
        assertEquals("logo1@example.test", mail.inlineParts.single().contentId)
        assertEquals("image/png", mail.inlineParts.single().mime)
        // The leaves in order: plain 0, html 1, picture 2, pdf 3.
        assertEquals("2", mail.inlineParts.single().part)
        assertEquals("3", mail.attachments.single().part)
        // Without a reference by cid: the picture is an attachment.
        val plain = parse(sectionsMail(html = "<p>no picture</p>"))
        assertEquals(listOf("logo.png", "a.pdf"), plain.attachments.map { it.name })
        assertTrue(plain.inlineParts.isEmpty())
    }

    private fun withPictures(html: String, vararg parts: String) =
        "From: a@example.test\r\nSubject: s\r\nMIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=\"r\"\r\n\r\n" +
            "--r\r\nContent-Type: text/html; charset=utf-8\r\n\r\n$html\r\n" +
            parts.joinToString("") { "--r\r\n$it\r\nContent-Transfer-Encoding: base64\r\n\r\nQUJD\r\n" } + "--r--\r\n"

    @Test fun cidIsComparedAsAnAddress() {
        val mail = parse(
            withPictures(
                "<img src=\"cid:logo%40example.test\"><img src=\"cid:a&amp;b@example.test\"><img src=\"cid:pic10@example.test\">",
                "Content-Type: image/png; name=\"l.png\"\r\nContent-ID: <logo@example.test>",
                "Content-Type: image/png; name=\"ab.png\"\r\nContent-ID: <a&b@example.test>",
                "Content-Type: image/png; name=\"p.png\"\r\nContent-ID: <pic1@example.test>",
            ),
        )
        assertEquals(listOf("l.png", "ab.png"), mail.inlineParts.map { it.name })
        // cid:pic1 is not cid:pic10.
        assertEquals(listOf("p.png"), mail.attachments.map { it.name })
    }

    @Test fun attachmentPartShownByCidStaysInTheList() {
        val mail = parse(
            withPictures(
                "<img src=\"cid:logo@example.test\">",
                "Content-Type: image/png; name=\"l.png\"\r\nContent-ID: <logo@example.test>\r\nContent-Disposition: attachment; filename=\"l.png\"",
            ),
        )
        assertEquals(listOf("l.png"), mail.attachments.map { it.name })
        assertTrue(mail.inlineParts.isEmpty())
    }

    @Test fun pictureWithoutNameAndIdIsAPart() {
        val mail = parse(withPictures("<p>x</p>", "Content-Type: image/jpeg"))
        assertEquals(listOf("attachment.jpeg"), mail.attachments.map { it.name })
        assertEquals("image/jpeg", mail.attachments.single().mime)
        assertEquals("1", mail.attachments.single().part)
    }

    @Test fun contentLocationIsReadFromThePartHead() {
        val mail = parse(
            withPictures(
                "<img src=\"https://pics.example.test/a/logo.png\">",
                "Content-Type: image/png; name=\"l.png\"\r\nContent-Location: https://pics.example.test/a/logo.png",
                "Content-Type: image/png; name=\"o.png\"\r\nContent-Location: https://pics.example.test/a/other.png",
            ),
        )
        assertEquals(listOf("l.png"), mail.inlineParts.map { it.name })
        assertEquals("https://pics.example.test/a/logo.png", mail.inlineParts.single().location)
        assertEquals("https://pics.example.test/a/other.png", mail.attachments.single().location)
    }

    @Test fun pop3Threads() {
        val mail = parse(
            sectionsMail(
                extra = "References: <a@example.test>\r\n <b@example.test>\r\nIn-Reply-To: <b@example.test>\r\n" +
                    "Reply-To: Re <reply@example.test>\r\nAuthentication-Results: mx.example.test; spf=pass\r\nX-Other: no\r\n",
            ),
        )
        assertEquals(listOf("<a@example.test>", "<b@example.test>"), mail.references)
        assertEquals("<b@example.test>", mail.inReplyTo)
        assertEquals(listOf("reply@example.test"), mail.replyTo)
        assertEquals(mapOf("authentication-results" to "mx.example.test; spf=pass"), mail.headers)
        assertNull(mail.serverThreadId)
        val bare = parse("From: a@example.test\r\n\r\nx\r\n")
        assertTrue(bare.references.isEmpty() && bare.replyTo.isEmpty() && bare.headers.isEmpty())
    }

    @Test fun htmlOnly() {
        val mail = parse(
            "From: a@example.test\r\nSubject: s\r\nContent-Type: text/html; charset=utf-8\r\n\r\n" +
                "<html><head><style>p{}</style></head><body><p>Hi there</p></body></html>\r\n",
        )
        assertTrue(mail.html!!.contains("<p>Hi there</p>"))
        assertEquals("Hi there", mail.text)
    }

    @Test fun attachmentAndUmlauts() {
        val subject = "=?UTF-8?B?" + java.util.Base64.getEncoder().encodeToString("Grüße".toByteArray()) + "?="
        val name = "=?UTF-8?B?" + java.util.Base64.getEncoder().encodeToString("Käse.txt".toByteArray()) + "?="
        val mail = parse(
            "From: =?UTF-8?Q?J=C3=BCrgen?= <j@example.test>\r\nSubject: $subject\r\nMIME-Version: 1.0\r\n" +
                "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: multipart/alternative; boundary=\"c\"\r\n\r\n" +
                "--c\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nplain text\r\n--c\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n\r\n<b>html text</b>\r\n--c--\r\n" +
                "--b\r\nContent-Type: application/octet-stream; name=\"$name\"\r\n" +
                "Content-Disposition: attachment; filename=\"$name\"\r\nContent-Transfer-Encoding: base64\r\n\r\nQUJDREVGRw==\r\n--b--\r\n",
        )
        assertEquals("Grüße", mail.subject)
        assertEquals("Jürgen", mail.fromName)
        assertEquals("plain text", mail.text.trim())
        assertTrue(mail.html!!.contains("html text"))
        assertEquals(1, mail.attachments.size)
        assertEquals("Käse.txt", mail.attachments[0].name)
    }

    @Test fun latin1Body() {
        val mail = parse(
            "From: a@example.test\r\nSubject: s\r\nContent-Type: text/plain; charset=iso-8859-1\r\n" +
                "Content-Transfer-Encoding: 8bit\r\n\r\nGrüße\r\n",
            Charsets.ISO_8859_1,
        )
        assertEquals("Grüße", mail.text.trim())
    }

    @Test fun missingDateUsesNow() {
        assertEquals(now, parse("From: a@example.test\r\nSubject: s\r\n\r\nbody\r\n").receivedAt)
    }

    @Test fun receivedBeatsDate() {
        val mail = parse(
            "Received: from x.example.test by y.example.test; Wed, 2 Dec 2026 11:30:00 +0000\r\n" +
                "Received: from w.example.test by x.example.test; Mon, 30 Nov 2026 08:00:00 +0000\r\n" +
                "Date: Tue, 1 Dec 2026 10:00:00 +0000\r\nFrom: a@example.test\r\n\r\nbody\r\n",
        )
        assertEquals(at("2026-12-02T11:30:00Z"), mail.receivedAt)
    }

    @Test fun futureDateIsNow() {
        val mail = parse("Date: Mon, 1 Jan 2035 10:00:00 +0000\r\nFrom: a@example.test\r\n\r\nbody\r\n")
        assertEquals(now, mail.receivedAt)
    }

    @Test fun brokenContentType() {
        val mail = parse("From: a@example.test\r\nSubject: s\r\nContent-Type: ;;garbage/\r\n\r\nstill readable\r\n")
        assertEquals("s", mail.subject)
        assertTrue(mail.text.contains("still readable"))
    }

    @Test fun brokenMultipart() {
        val mail = parse("From: a@example.test\r\nSubject: s\r\nContent-Type: multipart/mixed\r\n\r\nno boundary here\r\n")
        assertEquals("s", mail.subject)
        assertEquals("id-1", mail.remoteId)
    }

    @Test fun emptyFile() {
        val mail = parse("")
        assertEquals("id-1", mail.remoteId)
        assertEquals("", mail.subject)
        assertEquals("", mail.text)
        assertEquals(now, mail.receivedAt)
        assertNotNull(mail.flags)
    }

    @Test fun missingFile() {
        val mail = parseRawMail(File(tmp.root, "gone.eml"), "id-2", now)
        assertEquals("id-2", mail.remoteId)
    }
}
