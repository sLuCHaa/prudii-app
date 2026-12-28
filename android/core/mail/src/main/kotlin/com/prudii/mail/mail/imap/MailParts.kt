package com.prudii.mail.mail.imap

import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.rules.OwnPictures
import jakarta.mail.internet.MimeUtility
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.Locale
import org.eclipse.angus.mail.imap.protocol.BODYSTRUCTURE

/** The most of one text part that is loaded. */
internal const val MAX_PART_BYTES = 524_288

/** A text part of a mail: where it is, and how to read it. */
internal data class TextPart(val section: String, val encoding: String?, val charset: String?)

/** What a mail consists of, from its BODYSTRUCTURE. Attachments are only described. */
internal data class MailLayout(
    val plain: TextPart?, val html: TextPart?, val attachments: List<AttachmentInfo>,
    /** Pictures the HTML shows by cid:. Never in [attachments]. */
    val inlineParts: List<AttachmentInfo> = emptyList(),
    /** Sections of pictures that may be shown by Content-Location: the structure does not tell it, the head of the part does. */
    val locationProbes: List<String> = emptyList(),
)

/** The most heads of parts asked for to find a Content-Location. */
internal const val MAX_LOCATION_PROBES = 20

/** Whether the HTML shows this part, by cid: or by its Content-Location. Both compared as addresses, not as text. */
internal fun shownIn(html: String?, contentId: String?, location: String?): Boolean =
    html != null && OwnPictures.refersTo(html, contentId, location)

/**
 * [html] is the text of the HTML part, if known: only a part it points to by cid: or Content-Location is inline.
 * [locations]: Content-Location by section, as far as it was asked for.
 */
internal fun layoutOf(root: BODYSTRUCTURE?, html: String? = null, locations: Map<String, String> = emptyMap()): MailLayout {
    if (root == null) return MailLayout(null, null, emptyList())
    var plain: TextPart? = null
    var htmlPart: TextPart? = null
    val attachments = mutableListOf<AttachmentInfo>()
    val inline = mutableListOf<AttachmentInfo>()
    val probes = mutableListOf<String>()

    fun leaf(part: BODYSTRUCTURE, section: String) {
        val type = part.type.orEmpty().lowercase(Locale.ROOT)
        val subtype = part.subtype.orEmpty().lowercase(Locale.ROOT)
        val name = nameOf(part)
        val contentId = part.id?.trim()?.removePrefix("<")?.removeSuffix(">")?.takeIf { it.isNotEmpty() }
        val asAttachment = part.disposition.equals("attachment", ignoreCase = true)
        val isAttachment = asAttachment || type == "image" || (type != "text" && (name.isNotEmpty() || contentId != null)) || type == "message"
        if (isSignature(type, subtype, name)) return
        if (isAttachment) {
            val info = AttachmentInfo(
                attachmentName(name, type, subtype), maxOf(part.size, 0).toLong(), part = section, mime = "$type/$subtype",
                contentId = contentId, encoding = part.encoding, location = locations[section],
            )
            val shown = !asAttachment && type != "message" && shownIn(html, contentId, info.location)
            if (shown) inline += info else attachments += info
            val askable = !asAttachment && type == "image" && html != null && info.location == null &&
                !shownIn(html, contentId, null)
            if (askable) probes += section
        } else if (type == "text") {
            val text = TextPart(section, part.encoding, part.cParams?.get("charset"))
            when (subtype) {
                "plain" -> if (plain == null) plain = text
                "html" -> if (htmlPart == null) htmlPart = text
            }
        }
    }

    fun walk(part: BODYSTRUCTURE, section: String) {
        val children = part.bodies
        if (part.isMulti && children != null) {
            children.forEachIndexed { i, child ->
                walk(child, if (section.isEmpty()) "${i + 1}" else "$section.${i + 1}")
            }
        } else {
            leaf(part, section.ifEmpty { "1" })
        }
    }
    walk(root, "")
    return MailLayout(plain, htmlPart, attachments, inline, probes.take(MAX_LOCATION_PROBES))
}

/** The Content-Location of a part head (folded lines joined, no blanks in the address), or null. */
internal fun contentLocationOf(head: ByteArray): String? {
    val lines = String(head, Charsets.ISO_8859_1).replace("\r\n", "\n").replace(Regex("\n[ \t]+"), " ").split('\n')
    val line = lines.firstOrNull { it.startsWith("content-location:", ignoreCase = true) } ?: return null
    return line.substringAfter(':').trim().trim('"', '<', '>').filter { !it.isWhitespace() }
        .takeIf { it.isNotEmpty() && it.length <= 2000 }
}

/** A part with only a Content-ID has no file name; the list and the save dialog need one. */
internal fun attachmentName(name: String, type: String, subtype: String): String = when {
    name.isNotEmpty() -> name
    type == "image" && Regex("[a-z0-9]{2,5}").matches(subtype) -> "attachment.$subtype"
    else -> "attachment"
}

private fun nameOf(part: BODYSTRUCTURE): String {
    val raw = part.dParams?.get("filename") ?: part.cParams?.get("name") ?: return ""
    return try {
        MimeUtility.decodeText(raw)
    } catch (_: Exception) {
        raw
    }
}

/** A signature is mail metadata, not an attachment. */
private fun isSignature(type: String, subtype: String, name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    return lower.endsWith(".p7s") || lower.endsWith(".p7m") ||
        (type == "application" && ("pkcs7-signature" in subtype || "pkcs7-mime" in subtype || "pgp-signature" in subtype))
}

/**
 * Text of a part as it came from the server. Never throws: a wrong character set or a cut-off
 * encoding gives what is readable. [cut] says the part was cut at [MAX_PART_BYTES].
 */
internal fun decodeText(raw: ByteArray, part: TextPart, cut: Boolean): String {
    val bytes = undoTransferEncoding(raw, part.encoding)
    val text = String(bytes, charsetOf(part.charset))
    // The cut may split a character.
    return if (cut) text.trimEnd('\uFFFD') else text
}

private fun undoTransferEncoding(raw: ByteArray, encoding: String?): ByteArray =
    when (encoding?.lowercase(Locale.ROOT)) {
        "base64" -> try {
            val clean = raw.filter { it.toInt().toChar() !in "\r\n \t" }.toByteArray()
            // A cut-off part ends inside a group of four.
            val whole = clean.copyOf(clean.size - clean.size % 4)
            java.util.Base64.getMimeDecoder().decode(whole)
        } catch (_: IllegalArgumentException) {
            raw
        }
        "quoted-printable" -> try {
            MimeUtility.decode(ByteArrayInputStream(raw), "quoted-printable").readBytes()
        } catch (_: Exception) {
            raw
        }
        else -> raw
    }

private fun charsetOf(name: String?): Charset {
    if (name.isNullOrBlank()) return Charsets.UTF_8
    return try {
        Charset.forName(name.trim())
    } catch (_: Exception) {
        // Unknown name: every byte maps to a character, so nothing is lost for the reader.
        Charsets.ISO_8859_1
    }
}

private val DROPPED_BLOCKS = Regex("<(style|script|head|title)\\b[^>]*>.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val COMMENTS = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
private val LINE_BREAKS = Regex("<(br|/p|/div|/tr|/li|/h[1-6]|/table)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val TAGS = Regex("<[^>]*>")
private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
private val SPACES = Regex("[ \\t\\u00a0]+")
private val BLANK_LINES = Regex("\\n[ \\t]*(\\n[ \\t]*)+")

private val NAMED_ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
)

/** Plain text of an HTML mail. Style, script and head content is dropped, not shown. */
internal fun htmlToText(html: String): String {
    val withoutHidden = html.replace(COMMENTS, "").replace(DROPPED_BLOCKS, "")
    val withBreaks = withoutHidden.replace(LINE_BREAKS, "\n")
    val withoutTags = withBreaks.replace(TAGS, "")
    val decoded = decodeHtmlEntities(withoutTags)
    return decoded.replace("\r", "").replace(SPACES, " ")
        .lines().joinToString("\n") { it.trim() }
        .replace(BLANK_LINES, "\n\n")
        .trim()
}

/** Named (amp, lt, gt, quot, apos, nbsp) and numeric (`&#10;`, `&#x41;`) entities; anything else stays as written. */
fun decodeHtmlEntities(text: String): String = text.replace(ENTITY) { m ->
    val key = m.groupValues[1]
    when {
        key.startsWith("#x") || key.startsWith("#X") -> codePoint(key.drop(2), 16) ?: m.value
        key.startsWith("#") -> codePoint(key.drop(1), 10) ?: m.value
        else -> NAMED_ENTITIES[key.lowercase(Locale.ROOT)] ?: m.value
    }
}

private fun codePoint(digits: String, radix: Int): String? {
    val value = digits.toIntOrNull(radix) ?: return null
    return if (Character.isValidCodePoint(value)) String(Character.toChars(value)) else null
}
