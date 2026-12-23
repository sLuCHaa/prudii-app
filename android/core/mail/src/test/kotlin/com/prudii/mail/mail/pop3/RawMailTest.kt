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
