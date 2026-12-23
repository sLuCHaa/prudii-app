package com.prudii.mail.rules

/** One recipient of a mail. Address and name never appear in logs or messages. */
data class Recipient(val address: String, val name: String = "") {
    override fun toString() = "Recipient(redacted)"
}

private val ADDRESS = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
private const val FORBIDDEN = "<>,;\""

/** Splits at commas, semicolons and line breaks outside quotes and angle brackets. */
fun parseAddresses(input: String): List<Recipient> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var quoted = false
    var angle = false
    var escaped = false
    for (ch in input) {
        if (escaped) {
            escaped = false
        } else if (quoted && ch == '\\') {
            escaped = true
        } else if (ch == '"') {
            quoted = !quoted
        } else if (!quoted && ch == '<') {
            angle = true
        } else if (!quoted && ch == '>') {
            angle = false
        } else if (!quoted && !angle && (ch == ',' || ch == ';' || ch == '\n' || ch == '\r')) {
            parts += current.toString()
            current.clear()
            continue
        }
        current.append(ch)
    }
    parts += current.toString()
    return parts.map { it.trim() }.filter { it.isNotEmpty() }.map(::recipientOf)
}

private fun recipientOf(part: String): Recipient {
    val open = part.lastIndexOf('<')
    val close = part.lastIndexOf('>')
    if (open >= 0 && close > open) {
        val name = unquote(part.substring(0, open).trim())
        return Recipient(part.substring(open + 1, close).trim(), name)
    }
    return Recipient(part)
}

private fun unquote(text: String): String {
    if (text.length < 2 || !text.startsWith('"') || !text.endsWith('"')) return text.trim('"').trim()
    return text.substring(1, text.length - 1).replace(Regex("\\\\(.)"), "$1").trim()
}

/** Address with an ASCII domain, or null if nobody could get mail there. */
fun usableAddress(address: String): String? {
    val trimmed = address.trim()
    if (!ADDRESS.matches(trimmed) || trimmed.any { it in FORBIDDEN }) return null
    val at = trimmed.lastIndexOf('@')
    val local = trimmed.substring(0, at)
    if (local.any { it.code > 0x7e || it.code < 0x21 }) return null
    val domain = try {
        java.net.IDN.toASCII(trimmed.substring(at + 1), java.net.IDN.ALLOW_UNASSIGNED)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (domain.any { it.code > 0x7e || it.code < 0x21 } || '.' !in domain) return null
    return "$local@$domain"
}
