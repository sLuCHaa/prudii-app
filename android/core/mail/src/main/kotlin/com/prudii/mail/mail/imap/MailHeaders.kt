package com.prudii.mail.mail.imap

import com.prudii.mail.data.limitHeaders
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeUtility

/** Header fields asked for besides the stored ones. */
internal val THREAD_HEADERS = listOf("References", "In-Reply-To", "Reply-To")

/** What the header block of a mail says; each field is empty if it is missing or unreadable. */
internal class HeaderFields(
    val references: List<String>,
    val inReplyTo: String?,
    val replyTo: List<String>,
    val headers: Map<String, String>,
)

private val EMPTY = HeaderFields(emptyList(), null, emptyList(), emptyMap())
private val FOLD = Regex("\r?\n[ \t]+")
private val MESSAGE_ID = Regex("<[^<>\\s]+>")

/** Never throws: a block nobody can read gives empty fields. Values are never logged. */
internal fun parseHeaderFields(block: ByteArray?): HeaderFields {
    if (block == null || block.isEmpty()) return EMPTY
    return try {
        // Headers are ASCII; encoded words are decoded later, per field.
        val lines = String(block, Charsets.ISO_8859_1).replace(FOLD, " ").lines()
        val raw = LinkedHashMap<String, String>()
        val all = ArrayList<Pair<String, String>>()
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            if (name.isEmpty() || name.any { it.code <= 32 || it.code >= 127 }) continue
            all += name to line.substring(colon + 1).trim()
        }
        // The topmost value of a repeated field counts.
        for ((name, value) in all) if (name !in raw) raw[name] = value
        HeaderFields(
            references = raw["references"]?.let { MESSAGE_ID.findAll(it).map { m -> m.value }.toList() }.orEmpty(),
            inReplyTo = raw["in-reply-to"]?.let { MESSAGE_ID.find(it)?.value },
            replyTo = raw["reply-to"]?.let(::addresses).orEmpty(),
            headers = limitHeaders(raw.mapValues { decoded(it.value) }),
        )
    } catch (_: Exception) {
        EMPTY
    }
}

private fun decoded(value: String): String = try {
    MimeUtility.decodeText(value)
} catch (_: Exception) {
    value
}

private fun addresses(value: String): List<String> = try {
    InternetAddress.parseHeader(value, false).mapNotNull { it.address?.takeIf(String::isNotBlank) }
} catch (_: Exception) {
    emptyList()
}
