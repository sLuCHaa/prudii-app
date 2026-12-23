package com.prudii.mail.rules

/** The parts of a `mailto:` link that a draft uses. Other fields are ignored. */
data class MailtoParts(
    val to: List<String>,
    val cc: List<String>,
    val bcc: List<String>,
    val subject: String,
    val body: String,
) {
    override fun toString() = "MailtoParts(redacted)"
}

private const val SCHEME = "mailto:"

/** Reads a `mailto:` link; null if [uri] is none. Never throws. */
fun parseMailto(uri: String): MailtoParts? {
    if (!uri.startsWith(SCHEME, ignoreCase = true)) return null
    val rest = uri.substring(SCHEME.length).substringBefore('#')
    val to = mutableListOf<String>()
    val cc = mutableListOf<String>()
    val bcc = mutableListOf<String>()
    var subject = ""
    var body = ""
    fun list(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    to += list(percentDecode(rest.substringBefore('?')))
    if (rest.contains('?')) {
        for (pair in rest.substringAfter('?').split('&')) {
            if (!pair.contains('=')) continue
            val value = percentDecode(pair.substringAfter('='))
            when (pair.substringBefore('=').lowercase()) {
                "to" -> to += list(value)
                "cc" -> cc += list(value)
                "bcc" -> bcc += list(value)
                "subject" -> subject = value.replace(Regex("[\\r\\n]+"), " ").trim()
                "body" -> body = value
            }
        }
    }
    return MailtoParts(to, cc, bcc, subject, body)
}

/** `%XX` as UTF-8 bytes; a plus stays a plus; a broken sequence stays as it is. */
private fun percentDecode(s: String): String {
    if (!s.contains('%')) return s
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val hi = if (c == '%') Character.digit(s.getOrElse(i + 1) { 'x' }, 16) else -1
        val lo = if (hi >= 0) Character.digit(s.getOrElse(i + 2) { 'x' }, 16) else -1
        if (hi >= 0 && lo >= 0) {
            out.write(hi * 16 + lo)
            i += 3
        } else {
            val point = s.codePointAt(i)
            out.write(String(Character.toChars(point)).toByteArray(Charsets.UTF_8))
            i += Character.charCount(point)
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}
