package com.prudii.mail.data

/** The header names kept per mail: the signal headers of the scam and category checks, plus unsubscribe and authentication. */
val MAIL_HEADERS: List<String> = listOf(
    "list-id", "precedence", "auto-submitted", "feedback-id", "x-mailer", "x-mailgun-sid", "x-sg-eid", "x-mc-user", "x-ses-outgoing",
    "x-csa-complaints", "list-unsubscribe-post", "list-unsubscribe", "authentication-results",
)

private const val MAX_HEADER_CHARS = 200
private const val MAX_AUTH_CHARS = 4000

/** Keeps only the names in [MAIL_HEADERS] (lower-cased), trims the values and cuts them; empty values go. */
fun limitHeaders(raw: Map<String, String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for ((name, value) in raw) {
        val key = name.lowercase()
        if (key !in MAIL_HEADERS || key in out) continue
        val cut = value.trim().take(if (key == "authentication-results") MAX_AUTH_CHARS else MAX_HEADER_CHARS)
        if (cut.isNotEmpty()) out[key] = cut
    }
    return out
}

/**
 * The conversation of a mail within its account; never by subject. Order: the server's id, the key of an already stored
 * mail it answers ([known], youngest first: In-Reply-To, then References from the last to the first), the first
 * reference, In-Reply-To, the mail's own Message-ID.
 */
fun threadKey(serverThreadId: String?, references: List<String>, inReplyTo: String?, messageId: String?, known: (String) -> String?): String? {
    serverThreadId?.takeIf { it.isNotEmpty() }?.let { return it }
    val candidates = listOfNotNull(inReplyTo) + references.asReversed()
    for (id in candidates) known(id)?.let { return it }
    return references.firstOrNull() ?: inReplyTo ?: messageId
}
