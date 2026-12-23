package com.prudii.mail.mail.send

import com.prudii.mail.mail.pop3.extractRawPart
import com.prudii.mail.mail.pop3.parseRawMail
import com.prudii.mail.rules.Recipient
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random

class MimeBuilderTest {
    private val temp = mutableListOf<File>()

    @After
    fun clean() = temp.forEach { it.delete() }

    private fun file(size: Int, seed: Int = 1): File = File.createTempFile("att", ".bin").also {
        temp += it
        it.writeBytes(ByteArray(size).also { bytes -> Random(seed.toLong()).nextBytes(bytes) })
    }

    private fun mail(
        subject: String = "Hello", text: String = "Hi", html: String? = null, files: List<ComposedFile> = emptyList(),
        to: List<Recipient> = listOf(Recipient("to@example.test", "To")), cc: List<Recipient> = emptyList(),
        bcc: List<Recipient> = emptyList(), inReplyTo: String? = null, references: List<String> = emptyList(),
        from: Recipient = Recipient("me@example.test", "Me"),
    ) = ComposedMail(
        "<11111111-2222-3333-4444-555555555555@example.test>", 1_800_000_000_000, from, to, cc, bcc, subject, inReplyTo, references,
        text, html, files,
    )

    private fun build(mail: ComposedMail, withBcc: Boolean = false, withFiles: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        MimeBuilder.write(mail, withBcc, withFiles, out)
        return out.toByteArray()
    }

    private fun message(bytes: ByteArray) = MimeMessage(Session.getInstance(java.util.Properties()), ByteArrayInputStream(bytes))

    private fun headerNames(bytes: ByteArray): List<String> {
        val text = String(bytes, Charsets.ISO_8859_1)
        val head = text.substringBefore("\r\n\r\n")
        return head.split("\r\n").filter { it.isNotEmpty() && it[0] != ' ' && it[0] != '\t' }.map { it.substringBefore(':') }
    }

    @Test
    fun sameBytesParsedBack() {
        val a = file(1000, 1)
        val b = file(2345, 2)
        val text = "Grüße aus München ☃ 😀\r\nZweite Zeile mit Leerzeichen am Ende \r\n\r\n=3D und = Zeichen"
        val mail = mail(
            subject = "你好，世界 – Übersicht für März 😀 und noch ein ziemlich langer Betreff, der gefaltet werden muss",
            text = text,
            html = "<p>Gr\u00fc\u00dfe</p>",
            files = listOf(
                ComposedFile(a, "Übersicht – März.pdf", "application/pdf", null),
                ComposedFile(b, "zweite.bin", "application/octet-stream", null),
            ),
            cc = listOf(Recipient("cc@example.test", "Cäcilie")),
        )
        val bytes = build(mail)
        val raw = File.createTempFile("mail", ".eml").also { temp += it; it.writeBytes(bytes) }
        val parsed = parseRawMail(raw, "x", 1_800_000_000_000)
        assertEquals(mail.subject, parsed.subject)
        assertEquals(text.replace("\r\n", "\n").trim(), parsed.text.replace("\r\n", "\n").trim())
        assertEquals("<p>Gr\u00fc\u00dfe</p>", parsed.html?.trim())
        assertEquals(listOf("Übersicht – März.pdf", "zweite.bin"), parsed.attachments.map { it.name })
        assertEquals("me@example.test", parsed.fromAddress)
        assertEquals("to@example.test, cc@example.test", parsed.recipients)
        val sizes = parsed.attachments.map { it.part!!.toInt() }.map { index ->
            ByteArrayOutputStream().also { extractRawPart(raw, index, it) }.size()
        }
        assertEquals(listOf(1000, 2345), sizes)
        assertEquals("<11111111-2222-3333-4444-555555555555@example.test>", parsed.messageId)
        assertTrue(bytes.all { it >= 0 })
        val crlf = String(bytes, Charsets.ISO_8859_1)
        assertFalse(Regex("(?<!\r)\n").containsMatchIn(crlf))
        assertTrue(crlf.split("\r\n").all { it.length <= 998 })
    }

    @Test
    fun structure() {
        val img = file(10)
        val pdf = file(20)
        val files = listOf(ComposedFile(img, "logo.png", "image/png", "logo1@example.test"), ComposedFile(pdf, "a.pdf", "application/pdf", null))
        val full = String(build(mail(html = "<img src=\"cid:logo1@example.test\">", files = files)), Charsets.ISO_8859_1)
        val types = Regex("(?im)^Content-Type: ([a-z/]+)").findAll(full).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("multipart/mixed", "multipart/alternative", "text/plain", "multipart/related", "text/html", "image/png", "application/pdf"),
            types,
        )
        assertTrue(full.contains("Content-ID: <logo1@example.test>"))
        val htmlOnlyFiles = String(build(mail(html = "<p>x</p>"), withFiles = true), Charsets.ISO_8859_1)
        assertEquals(
            listOf("multipart/alternative", "text/plain", "text/html"),
            Regex("(?im)^Content-Type: ([a-z/]+)").findAll(htmlOnlyFiles).map { it.groupValues[1] }.toList(),
        )
        val noFiles = String(build(mail(html = "<img src=\"cid:logo1@example.test\">", files = files), withFiles = false), Charsets.ISO_8859_1)
        assertFalse(noFiles.contains("image/png"))
        assertFalse(noFiles.contains("a.pdf"))
    }

    @Test
    fun noHiddenRecipients() {
        val secret = "hidden@example.test"
        val mail = mail(bcc = listOf(Recipient(secret, "Geheim")))
        val without = String(build(mail, withBcc = false), Charsets.ISO_8859_1)
        assertFalse(without.contains(secret))
        assertFalse(without.contains("Geheim"))
        val with = String(build(mail, withBcc = true), Charsets.ISO_8859_1)
        assertEquals(1, with.split(secret).size - 1)
        assertEquals(1, Regex("(?m)^Bcc:.*hidden@example.test").findAll(with).count())
        assertTrue(with.contains("X-Prudii-Id: 11111111-2222-3333-4444-555555555555\r\n"))
        assertFalse(without.contains("X-Prudii-Id"))
    }

    @Test
    fun headerInjection() {
        val evil = "\r\nBcc: x@example.test"
        val bytes = build(
            mail(
                subject = "Betreff$evil", to = listOf(Recipient("to@example.test", "Name$evil")),
                files = listOf(ComposedFile(file(5), "datei$evil.txt", "text/plain", null)),
            ),
        )
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse(Regex("(?m)^Bcc:").containsMatchIn(text))
        assertFalse(Regex("(?mi)^x@example").containsMatchIn(text))
        assertNull(message(bytes).getHeader("Bcc"))
        val mime = message(bytes).content as jakarta.mail.Multipart
        for (i in 0 until mime.count) assertNull(mime.getBodyPart(i).getHeader("Bcc"))
        assertTrue(runCatching { build(mail(to = listOf(Recipient("a@example.test$evil")))) }.exceptionOrNull() is IllegalArgumentException)
        val evilMime = String(build(mail(files = listOf(ComposedFile(file(5), "a.txt", "text/plain$evil", "id$evil")))), Charsets.ISO_8859_1)
        assertFalse(Regex("(?m)^Bcc:").containsMatchIn(evilMime))
    }

    @Test
    fun threading() {
        val refs = (1..40).map { "<ref-$it-a{30}@example.test>" }
        val bytes = build(mail(inReplyTo = refs.last(), references = refs))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.split("\r\n").all { it.length <= 998 })
        assertTrue(text.substringBefore("\r\n\r\n").split("\r\n").all { it.length <= 78 })
        val message = message(bytes)
        assertEquals(refs, message.getHeader("References")!!.single().split(Regex("\\s+")))
        assertEquals(refs.last(), message.getHeader("In-Reply-To")!!.single().trim())
    }

    @Test
    fun noDeviceTraces() {
        val bytes = build(
            mail(inReplyTo = "<a@example.test>", references = listOf("<a@example.test>"), cc = listOf(Recipient("c@example.test")), html = "<p>x</p>"),
        )
        assertEquals(
            listOf("Message-ID", "Date", "From", "To", "Cc", "Subject", "In-Reply-To", "References", "MIME-Version", "Content-Type"),
            headerNames(bytes),
        )
        val id = newMessageId("me@Example.test")
        assertTrue(id, Regex("<[0-9a-f-]{36}@Example\\.test>").matches(id))
        assertTrue(newMessageId("broken").endsWith("@localhost>"))
        val full = String(build(mail(html = "<p>x</p>", files = listOf(ComposedFile(file(5), "a.bin", "application/octet-stream", null)))), Charsets.ISO_8859_1)
        assertFalse(full.lowercase().contains("prudii"))
        assertTrue(String(build(mail(), withBcc = true), Charsets.ISO_8859_1).contains("X-Prudii-Id: "))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.contains("Date: Fri, 15 Jan 2027 08:00:00 +0000\r\n"))
    }

    @Test
    fun plainOnly() {
        val bytes = build(mail(text = "Nur Text äöü"))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertEquals(1, Regex("(?im)^Content-Type:").findAll(text).count())
        assertTrue(text.contains("Content-Type: text/plain; charset=utf-8\r\n"))
        assertFalse(text.contains("boundary"))
        val parsed = parseRawMail(File.createTempFile("mail", ".eml").also { temp += it; it.writeBytes(bytes) }, "x", 0)
        assertEquals("Nur Text äöü", parsed.text.trim())
    }

    @Test
    fun bigFile() {
        val big = File.createTempFile("big", ".bin").also { temp += it }
        java.io.RandomAccessFile(big, "rw").use { it.setLength(20L * 1024 * 1024) }
        val java = File(System.getProperty("java.home"), "bin/" + if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java").absolutePath
        val argFile = File.createTempFile("args", ".txt").also { temp += it }
        argFile.writeText("-cp \"" + System.getProperty("java.class.path").replace("\\", "/") + "\"\n")
        val process = ProcessBuilder(java, "-Xmx64m", "@" + argFile.absolutePath, "com.prudii.mail.mail.send.BigFileMainKt", big.absolutePath)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        assertTrue(output, output.trim().toLong() > 20L * 1024 * 1024 * 4 / 3)
    }

    @Test
    fun singleLayerEndsWithLineBreak() {
        val qp = String(build(mail(text = "no newline at end")), Charsets.ISO_8859_1)
        assertTrue(qp.endsWith("end\r\n"))
        assertFalse(qp.endsWith("\r\n\r\n"))
        val base64 = String(build(mail(text = "日本語のテキスト、改行なし")), Charsets.ISO_8859_1)
        assertTrue(base64.contains("Content-Transfer-Encoding: base64"))
        assertTrue(base64.endsWith("\r\n"))
        val withBreak = String(build(mail(text = "line\r\n")), Charsets.ISO_8859_1)
        assertTrue(withBreak.endsWith("line\r\n"))
    }

    @Test
    fun unusableAddressStopsTheMail() {
        for (bad in listOf("no-at", "a b@example.test", "müller@example.test")) {
            val error = try {
                build(mail(to = listOf(Recipient(bad))))
                null
            } catch (e: IllegalArgumentException) {
                e
            }
            assertTrue(error != null)
            assertFalse(error!!.message.orEmpty().contains(bad))
        }
        val text = String(build(mail(to = listOf(Recipient("a@münchen.example.test")))), Charsets.ISO_8859_1)
        assertTrue(text.contains("a@xn--mnchen-3ya.example.test"))
    }

    @Test
    fun messageIdPunycode() {
        assertTrue(newMessageId("a@münchen.example.test").endsWith("@xn--mnchen-3ya.example.test>"))
    }
}
