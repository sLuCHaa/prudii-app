package com.prudii.mail.rules

/**
 * What the scam rules need to know about the headers of a mail.
 * Same result as `signal_headers_json` followed by `HeaderSignals::parse` in
 * `src-tauri/src/categorize/signals.rs`. [parse] takes raw header names and values.
 */
class HeaderSignals internal constructor(
    val listId: Boolean,
    val unsubscribe: Boolean,
    val oneClick: Boolean,
    val precedenceBulk: Boolean,
    val autoSubmitted: Boolean,
    val feedbackId: Boolean,
    val esp: String?,
    internal val auth: AuthResults?,
) {
    /** True for lists, newsletters and mails of a mass mailing service. */
    val isBulk: Boolean get() = listId || unsubscribe || precedenceBulk || esp != null

    override fun toString(): String = "HeaderSignals(redacted)"

    companion object {
        private val SIGNAL_HEADERS = listOf(
            "List-Id", "Precedence", "Auto-Submitted", "Feedback-ID", "X-Mailer", "X-Mailgun-Sid", "X-SG-EID", "X-MC-User",
            "X-SES-Outgoing", "X-CSA-Complaints", "List-Unsubscribe-Post",
        )
        private const val MAX_VALUE_CHARS = 200
        private val ESP_HEADERS = listOf(
            "x-mailgun-sid" to "Mailgun", "x-sg-eid" to "SendGrid", "x-mc-user" to "Mailchimp", "x-ses-outgoing" to "Amazon SES",
        )
        private val ESP_MAILERS = listOf(
            "mailchimp" to "Mailchimp", "brevo" to "Brevo", "sendinblue" to "Brevo", "hubspot" to "HubSpot",
            "klaviyo" to "Klaviyo", "cleverreach" to "CleverReach", "rapidmail" to "rapidmail", "mailjet" to "Mailjet",
        )

        private fun ascii(s: String) = s.map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")

        fun parse(headers: Map<String, String>): HeaderSignals {
            val lower = HashMap<String, String>()
            for ((k, v) in headers) lower.putIfAbsent(ascii(k), v)
            val kept = HashMap<String, String>()
            for (name in SIGNAL_HEADERS) {
                val raw = lower[ascii(name)] ?: continue
                val v = raw.trim()
                val cut = if (v.codePointCount(0, v.length) > MAX_VALUE_CHARS) v.substring(0, v.offsetByCodePoints(0, MAX_VALUE_CHARS)) else v
                if (cut.isNotEmpty()) kept[ascii(name)] = cut
            }
            fun get(key: String) = kept[key]?.trim().orEmpty()
            val precedence = ascii(get("precedence"))
            val autoSubmitted = ascii(get("auto-submitted"))
            val mailer = ascii(get("x-mailer"))
            val esp = ESP_HEADERS.firstOrNull { it.first in kept }?.second
                ?: ESP_MAILERS.firstOrNull { mailer.contains(it.first) }?.second
            return HeaderSignals(
                listId = get("list-id").isNotEmpty(),
                unsubscribe = lower["list-unsubscribe"].orEmpty().isNotBlank(),
                oneClick = ascii(get("list-unsubscribe-post")).contains("list-unsubscribe=one-click"),
                precedenceBulk = precedence in setOf("bulk", "list", "junk") || "x-csa-complaints" in kept,
                autoSubmitted = autoSubmitted.isNotEmpty() && autoSubmitted != "no",
                feedbackId = get("feedback-id").isNotEmpty(),
                esp = esp,
                auth = lower["authentication-results"]?.let { AuthResults.parse(it) },
            )
        }
    }
}
