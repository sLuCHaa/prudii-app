package com.prudii.mail.mail.send

import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.usableAddress
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** A mail ready to be written. Addresses, subject and text never appear in [toString]. */
data class ComposedMail(
    val messageId: String, val date: Long, val from: Recipient,
    val to: List<Recipient>, val cc: List<Recipient>, val bcc: List<Recipient>,
    val subject: String, val inReplyTo: String?, val references: List<String>,
    val text: String, val html: String?, val files: List<ComposedFile>,
) {
    override fun toString() = "ComposedMail(redacted)"
}

/** [contentId] is set for pictures the HTML shows by cid:. */
data class ComposedFile(val file: File, val name: String, val mime: String, val contentId: String?) {
    override fun toString() = "ComposedFile(redacted)"
}

/** "<uuid@domain>", the domain is the sender's (never the name of this device). */
fun newMessageId(fromAddress: String): String {
    val domain = fromAddress.substringAfterLast('@', "").trim().let { d ->
        try {
            java.net.IDN.toASCII(d, java.net.IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
            ""
        }
    }.takeIf { it.isNotEmpty() && it.all { c -> c.code in 0x21..0x7e && c != '<' && c != '>' } } ?: "localhost"
    return "<${UUID.randomUUID()}@$domain>"
}

object MimeBuilder {
    private const val CRLF = "\r\n"
    private const val LINE = 76
    private val DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    /** [withBcc] only for Outlook, which reads the recipients from the mail itself. */
    fun write(mail: ComposedMail, withBcc: Boolean, withFiles: Boolean, out: OutputStream) {
        val files = if (withFiles) mail.files else emptyList()
        val html = mail.html
        val inline = if (html != null) files.filter { it.contentId != null } else emptyList()
        val regular = files - inline.toSet()
        val head = StringBuilder()
        header(head, "Message-ID", ascii(mail.messageId))
        header(head, "Date", DATE.format(Instant.ofEpochMilli(mail.date)))
        header(head, "From", addresses(listOf(mail.from)))
        if (mail.to.isNotEmpty()) header(head, "To", addresses(mail.to))
        if (mail.cc.isNotEmpty()) header(head, "Cc", addresses(mail.cc))
        if (withBcc && mail.bcc.isNotEmpty()) header(head, "Bcc", addresses(mail.bcc))
        header(head, "Subject", words(mail.subject))
        mail.inReplyTo?.let { brackets(it) }?.takeIf { it != "<>" }?.let { header(head, "In-Reply-To", it) }
        val references = mail.references.map { brackets(it) }.filter { it != "<>" }
        if (references.isNotEmpty()) header(head, "References", references.joinToString(" "))
        if (withBcc) {
            val id = ascii(mail.messageId).removePrefix("<").substringBefore('@')
            if (id.isNotEmpty()) header(head, "X-Prudii-Id", id)
        }
        header(head, "MIME-Version", "1.0")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))

        val text = textPart("text/plain", mail.text)
        val body: Part = when {
            regular.isEmpty() && html == null -> text
            else -> {
                var main: Part = text
                if (html != null) {
                    var htmlSide: Part = textPart("text/html", html)
                    if (inline.isNotEmpty()) htmlSide = multipart("related", listOf(htmlSide) + inline.map { filePart(it, true) })
                    main = multipart("alternative", listOf(text, htmlSide))
                }
                if (regular.isEmpty()) main else multipart("mixed", listOf(main) + regular.map { filePart(it, false) })
            }
        }
        var last = 0
        val tracked = object : FilterOutputStream(out) {
            override fun write(b: Int) { last = b; out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { if (len > 0) last = b[off + len - 1].toInt(); out.write(b, off, len) }
        }
        body.write(tracked)
        if (last != '\n'.code) out.write(CRLF.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun interface Body {
        fun write(out: OutputStream)
    }

    /** One MIME entity: its own header lines (already folded, without the empty line) and its body. */
    private class Part(val headers: List<String>, val body: Body) {
        fun write(out: OutputStream) {
            val sb = StringBuilder()
            for (line in headers) sb.append(line).append(CRLF)
            sb.append(CRLF)
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            body.write(out)
        }
    }

    private fun multipart(subtype: String, parts: List<Part>): Part {
        val boundary = "=_" + UUID.randomUUID().toString().replace("-", "")
        return Part(listOf("Content-Type: multipart/$subtype;", " boundary=\"$boundary\"")) { out ->
            for (part in parts) {
                out.write("--$boundary$CRLF".toByteArray(Charsets.ISO_8859_1))
                part.write(out)
                out.write(CRLF.toByteArray(Charsets.ISO_8859_1))
            }
            out.write("--$boundary--$CRLF".toByteArray(Charsets.ISO_8859_1))
        }
    }

    private fun textPart(type: String, text: String): Part {
        val bytes = text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", CRLF).toByteArray(Charsets.UTF_8)
        val foreign = bytes.count { it < 0 }
        val base64 = foreign * 3 > bytes.size
        return Part(
            listOf("Content-Type: $type; charset=utf-8", "Content-Transfer-Encoding: ${if (base64) "base64" else "quoted-printable"}"),
        ) { out ->
            if (base64) base64(bytes.inputStream(), out) else quotedPrintable(bytes, out)
        }
    }

    private fun filePart(file: ComposedFile, inline: Boolean): Part {
        val mime = file.mime.trim().takeIf { Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+").matches(it) } ?: "application/octet-stream"
        val headers = mutableListOf("Content-Type: $mime")
        headers += "Content-Transfer-Encoding: base64"
        val id = file.contentId?.filter { it.code in 0x21..0x7e && it != '<' && it != '>' }
        if (inline && !id.isNullOrEmpty()) headers += "Content-ID: <$id>"
        val parameter = filenameParameter(file.name)
        val disposition = if (inline) "inline" else "attachment"
        headers += "Content-Disposition: $disposition;"
        headers += parameter.map { " $it" }
        return Part(headers) { out -> file.file.inputStream().use { base64(it, out) } }
    }

    /** RFC 2231 for names with more than ASCII, split so that no line gets long. */
    private fun filenameParameter(raw: String): List<String> {
        val name = clean(raw).ifEmpty { "file" }
        if (name.all { it.code in 0x20..0x7e }) {
            val escaped = name.replace("\\", "\\\\").replace("\"", "\\\"")
            return listOf("filename=\"$escaped\"")
        }
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            i += Character.charCount(cp)
            val piece = StringBuilder()
            for (b in String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                if (c in 0x30..0x39 || c in 0x41..0x5a || c in 0x61..0x7a || c == '.'.code || c == '-'.code || c == '_'.code) piece.append(c.toChar())
                else piece.append('%').append("%02X".format(c))
            }
            if (current.length + piece.length > 60) {
                chunks += current.toString()
                current.clear()
            }
            current.append(piece)
        }
        chunks += current.toString()
        if (chunks.size == 1) return listOf("filename*=utf-8''${chunks[0]}")
        return chunks.mapIndexed { n, chunk ->
            val prefix = if (n == 0) "utf-8''" else ""
            "filename*$n*=$prefix$chunk" + if (n < chunks.size - 1) ";" else ""
        }
    }

    // ---- headers ----

    /** Control characters (line breaks above all) never get into a header. */
    private fun clean(text: String) = text.map { if (it.code < 0x20 || it.code == 0x7f) ' ' else it }.joinToString("").trim()

    private fun ascii(text: String) = clean(text).filter { it.code in 0x20..0x7e }

    private fun brackets(id: String): String {
        val t = ascii(id).filter { !it.isWhitespace() && it != '<' && it != '>' }
        return "<$t>"
    }

    private fun header(sb: StringBuilder, name: String, value: String) {
        sb.append(fold("$name: ", value)).append(CRLF)
    }

    /** Breaks at spaces so that no line is longer than [LINE]; one word longer than 900 is cut anyway. */
    private fun fold(prefix: String, value: String): String {
        val sb = StringBuilder(prefix)
        var line = prefix.length
        var first = true
        for (word in value.split(' ')) {
            if (word.isEmpty()) continue
            val pieces = word.chunked(900)
            for ((index, piece) in pieces.withIndex()) {
                val needed = (if (first) 0 else 1) + piece.length
                if (!first && index == 0 && line + needed > LINE) {
                    sb.append(CRLF).append(' ')
                    line = 1
                    sb.append(piece)
                    line += piece.length
                } else if (index > 0) {
                    sb.append(CRLF).append(' ').append(piece)
                    line = 1 + piece.length
                } else {
                    if (!first) {
                        sb.append(' ')
                        line++
                    }
                    sb.append(piece)
                    line += piece.length
                }
                first = false
            }
        }
        return sb.toString()
    }

    /** Plain text as it is when it is ASCII, else RFC 2047 words of at most 45 bytes (75 characters). */
    private fun words(text: String): String {
        val value = clean(text)
        if (value.all { it.code in 0x20..0x7e }) return value
        val out = mutableListOf<String>()
        val chunk = java.io.ByteArrayOutputStream()
        var i = 0
        fun flush() {
            if (chunk.size() > 0) out += "=?utf-8?B?" + Base64.getEncoder().encodeToString(chunk.toByteArray()) + "?="
            chunk.reset()
        }
        while (i < value.length) {
            val cp = value.codePointAt(i)
            i += Character.charCount(cp)
            val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            if (chunk.size() + bytes.size > 45) flush()
            chunk.write(bytes)
        }
        flush()
        return out.joinToString(" ")
    }

    private fun addresses(list: List<Recipient>): String = list.joinToString(", ") { one(it) }

    private fun one(recipient: Recipient): String {
        val raw = clean(recipient.address)
        val address = usableAddress(raw) ?: throw IllegalArgumentException("unusable address")
        val name = clean(recipient.name)
        if (name.isEmpty()) return address
        val phrase = if (name.all { it.code in 0x20..0x7e }) "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else words(name)
        return "$phrase <$address>"
    }

    // ---- bodies ----

    /** Base64 in lines of 76 characters; [out] stays open. */
    private fun base64(input: java.io.InputStream, out: OutputStream) {
        val encoder = Base64.getMimeEncoder(LINE, CRLF.toByteArray()).wrap(object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() = out.flush()
        })
        val buffer = ByteArray(8192 * 3)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            encoder.write(buffer, 0, n)
        }
        encoder.close()
    }

    private fun quotedPrintable(bytes: ByteArray, out: OutputStream) {
        val sb = StringBuilder()
        var length = 0
        fun put(token: String) {
            if (length + token.length > LINE - 1) {
                sb.append('=').append(CRLF)
                length = 0
            }
            sb.append(token)
            length += token.length
        }
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xff
            if (b == '\r'.code && i + 1 < bytes.size && bytes[i + 1] == '\n'.code.toByte()) {
                sb.append(CRLF)
                length = 0
                i += 2
                continue
            }
            val next = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xff else -1
            val lineEnd = next == -1 || next == '\r'.code
            val plain = (b in 0x21..0x7e && b != '='.code) || ((b == ' '.code || b == '\t'.code) && !lineEnd)
            put(if (plain) b.toChar().toString() else "=%02X".format(b))
            i++
        }
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }
}
