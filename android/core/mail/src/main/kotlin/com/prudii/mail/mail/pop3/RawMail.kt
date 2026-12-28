package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MAIL_HEADERS
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.imap.MAX_PART_BYTES
import com.prudii.mail.mail.imap.THREAD_HEADERS
import com.prudii.mail.mail.imap.TextPart
import com.prudii.mail.mail.imap.attachmentName
import com.prudii.mail.mail.imap.contentLocationOf
import com.prudii.mail.mail.imap.decodeText
import com.prudii.mail.mail.imap.htmlToText
import com.prudii.mail.mail.imap.parseHeaderFields
import com.prudii.mail.mail.imap.shownIn
import jakarta.mail.Message
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.internet.MimeUtility
import jakarta.mail.util.SharedFileInputStream
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.Properties

private val SESSION: Session = Session.getInstance(
    Properties().apply {
        setProperty("mail.mime.decodefilename", "true")
        setProperty("mail.mime.decodeparameters", "true")
        setProperty("mail.mime.address.strict", "false")
        setProperty("mail.mime.ignoreunknownencoding", "true")
        setProperty("mail.mime.multipart.ignoremissingendboundary", "true")
        setProperty("mail.mime.multipart.ignoremissingboundaryparameter", "true")
        setProperty("mail.mime.multipart.allowempty", "true")
    },
)

/** Depth and count limits against mails built to be expensive. */
private const val MAX_DEPTH = 16
private const val MAX_PARTS = 500

/**
 * MIME source → mail. Broken input still gives a mail, never an exception.
 * [receivedAt] is the time to use when the mail says nothing usable (and the limit for dates in the future): the time of
 * the fetch. The mail's own time is the date of the topmost Received header, else Date.
 */
fun parseRawMail(source: File, remoteId: String, receivedAt: Long): NewMail {
    val empty = NewMail(
        remoteId = remoteId, messageId = null, gmailId = null, subject = "", fromName = "", fromAddress = "", recipients = "",
        receivedAt = receivedAt, flags = MailFlags(read = false, starred = false), attachments = emptyList(), text = "", html = null,
    )
    return try {
        SharedFileInputStream(source).use { input ->
            val message = MimeMessage(SESSION, input)
            build(message, empty, receivedAt)
        }
    } catch (_: Exception) {
        empty
    }
}

/** [attached]: the mail says it is an attachment, so it is never inline. */
private class Candidate(val info: AttachmentInfo, val attached: Boolean)

private class Found {
    var plain: String? = null
    var html: String? = null
    val attachments = mutableListOf<Candidate>()
    var parts = 0
    /** Number of leaves (parts that are no multipart) seen so far; the number of the next one. */
    var leaves = 0
}

private fun build(message: MimeMessage, empty: NewMail, now: Long): NewMail {
    val found = Found()
    try {
        walk(message, found, 0)
    } catch (_: Exception) {
        // What was found before the break is kept.
    }
    val html = found.html
    val (inlineCandidates, fileCandidates) = found.attachments.partition { shows(html, it) }
    val inline = inlineCandidates.map { it.info }
    val files = fileCandidates.map { it.info }
    val block = guard {
        message.getMatchingHeaderLines((THREAD_HEADERS + MAIL_HEADERS).toTypedArray()).toList().joinToString("\r\n", postfix = "\r\n")
            .toByteArray(Charsets.ISO_8859_1)
    }
    val fields = parseHeaderFields(block)
    val from = guard { (message.from?.firstOrNull() as? InternetAddress) }
    val recipients = listOf(Message.RecipientType.TO, Message.RecipientType.CC).flatMap { kind ->
        guard { message.getRecipients(kind)?.toList() }.orEmpty()
    }.mapNotNull { (it as? InternetAddress)?.address }.joinToString(", ")
    return empty.copy(
        messageId = guard { message.messageID }?.trim()?.takeIf { it.isNotEmpty() },
        subject = guard { message.subject }.orEmpty(),
        fromName = from?.personal.orEmpty(),
        fromAddress = from?.address.orEmpty(),
        recipients = recipients,
        receivedAt = dateOf(message, now),
        attachments = files,
        inlineParts = inline,
        inReplyTo = fields.inReplyTo,
        references = fields.references,
        replyTo = fields.replyTo,
        headers = fields.headers,
        text = found.plain ?: found.html?.let(::htmlToText).orEmpty(),
        html = found.html,
    )
}

/** A picture the HTML shows by cid: or Content-Location is inline; every other part is an attachment. */
private fun shows(html: String?, candidate: Candidate): Boolean =
    !candidate.attached && shownIn(html, candidate.info.contentId, candidate.info.location)

private inline fun <T> guard(block: () -> T): T? = try {
    block()
} catch (_: Exception) {
    null
}

/** The topmost Received line ends with the date the server got the mail. */
private fun dateOf(message: MimeMessage, now: Long): Long {
    val received = guard { message.getHeader("Received") }?.firstNotNullOfOrNull { line ->
        line.substringAfterLast(';', "").trim().takeIf { it.isNotEmpty() }?.let(::parseDate)
    }
    val date = received ?: guard { message.sentDate }
    val time = date?.time ?: return now
    return if (time > now) now else time
}

private fun parseDate(text: String): Date? = guard {
    val clean = text.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").replace(Regex("\\s+"), " ").trim()
    jakarta.mail.internet.MailDateFormat().parse(clean)
}

private fun walk(part: Part, found: Found, depth: Int) {
    if (depth > MAX_DEPTH || ++found.parts > MAX_PARTS) return
    val type = guard { part.contentType }?.let { guard { jakarta.mail.internet.ContentType(it) } }
    val primary = type?.primaryType?.lowercase(Locale.ROOT) ?: "text"
    val subtype = type?.subType?.lowercase(Locale.ROOT) ?: "plain"
    if (primary == "multipart") {
        val multi = guard { part.content as? MimeMultipart } ?: guard { MimeMultipart(part.dataHandler.dataSource) } ?: return
        for (i in 0 until multi.count) guard { walk(multi.getBodyPart(i), found, depth + 1) }
        return
    }
    val index = found.leaves++
    val name = guard { part.fileName }?.let { guard { MimeUtility.decodeText(it) } ?: it }.orEmpty()
    val disposition = guard { part.disposition }.orEmpty()
    val contentId = guard { part.getHeader("Content-ID")?.firstOrNull() }
        ?.trim()?.removePrefix("<")?.removeSuffix(">")?.takeIf { it.isNotEmpty() }
    val location = guard { part.getHeader("Content-Location")?.firstOrNull() }
        ?.let { contentLocationOf("Content-Location: $it".toByteArray(Charsets.ISO_8859_1)) }
    val asAttachment = disposition.equals(Part.ATTACHMENT, ignoreCase = true)
    val isAttachment = asAttachment || primary == "image" || (primary != "text" && (name.isNotEmpty() || contentId != null)) || primary == "message"
    if (isSignature(primary, subtype, name)) return
    if (isAttachment) {
        found.attachments += Candidate(
            AttachmentInfo(attachmentName(name, primary, subtype), maxOf(guard { part.size } ?: 0, 0).toLong(), part = index.toString(), mime = "$primary/$subtype", contentId = contentId, location = location),
            asAttachment || primary == "message",
        )
    } else if (primary == "text") {
        when (subtype) {
            "plain" -> if (found.plain == null) found.plain = text(part, type)
            "html" -> if (found.html == null) found.html = text(part, type)
        }
    }
}

private fun isSignature(type: String, subtype: String, name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    return lower.endsWith(".p7s") || lower.endsWith(".p7m") ||
        (type == "application" && ("pkcs7-signature" in subtype || "pkcs7-mime" in subtype || "pgp-signature" in subtype))
}

/** At most [MAX_PART_BYTES] of one text part, transfer encoding already undone by the stream. */
private fun text(part: Part, type: jakarta.mail.internet.ContentType?): String? = guard {
    val buffer = ByteArray(MAX_PART_BYTES)
    var length = 0
    part.inputStream.use { input ->
        while (length < buffer.size) {
            val n = input.read(buffer, length, buffer.size - length)
            if (n < 0) break
            length += n
        }
    }
    val cut = length == buffer.size
    decodeText(buffer.copyOf(length), TextPart("", null, type?.getParameter("charset")), cut)
}


/**
 * Writes the decoded bytes of the leaf with this number (counted as [parseRawMail] counts) to [out]. False if the mail
 * has no such leaf. A write error of [out] passes through as it is.
 */
fun extractRawPart(source: File, index: Int, out: java.io.OutputStream): Boolean {
    val found = Found()
    return SharedFileInputStream(source).use { input ->
        val message = try {
            MimeMessage(SESSION, input)
        } catch (_: Exception) {
            return false
        }
        val leaf = findLeaf(message, index, found, 0) ?: return false
        val stream = try {
            leaf.inputStream
        } catch (_: Exception) {
            return false
        }
        stream.use { it.copyTo(out) }
        true
    }
}

private fun findLeaf(part: Part, index: Int, found: Found, depth: Int): Part? {
    if (depth > MAX_DEPTH || ++found.parts > MAX_PARTS) return null
    val type = guard { part.contentType }?.let { guard { jakarta.mail.internet.ContentType(it) } }
    if ((type?.primaryType?.lowercase(Locale.ROOT) ?: "text") == "multipart") {
        val multi = guard { part.content as? MimeMultipart } ?: guard { MimeMultipart(part.dataHandler.dataSource) } ?: return null
        for (i in 0 until multi.count) {
            val hit = guard { findLeaf(multi.getBodyPart(i), index, found, depth + 1) }
            if (hit != null) return hit
        }
        return null
    }
    return if (found.leaves++ == index) part else null
}
