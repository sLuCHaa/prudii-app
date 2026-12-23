package com.prudii.mail.rules

/** One recipient of a mail. Address and name never appear in logs or messages. */
data class Recipient(val address: String, val name: String = "") {
    override fun toString() = "Recipient(redacted)"
}
