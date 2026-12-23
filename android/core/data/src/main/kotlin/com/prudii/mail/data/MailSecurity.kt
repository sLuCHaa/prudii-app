package com.prudii.mail.data

/** Replaces MailSecurity; the names stay because they are on disk. */
enum class MailSecurity { TLS, STARTTLS }

/** Where the outgoing mail will go. Sending comes later; the data is kept from now on. */
data class SmtpSettings(val host: String, val port: Int, val security: MailSecurity) {
    override fun toString() = "SmtpSettings(redacted)"
}

/** The preset of an account that was typed in by hand. */
const val CUSTOM_PRESET = "custom"
