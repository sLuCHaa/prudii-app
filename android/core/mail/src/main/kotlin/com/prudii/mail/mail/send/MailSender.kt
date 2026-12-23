package com.prudii.mail.mail.send

import com.prudii.mail.data.db.OutboxReason
import java.io.File
import java.io.OutputStream

/** A mail ready to go out. Nothing of it appears in [toString]. */
class OutgoingMail(
    val accountId: String,
    val messageId: String,
    val from: String,
    /** The envelope: to, cc and bcc, each once. */
    val recipients: List<String>,
    val bcc: List<String>,
    val source: File,
    val files: List<ComposedFile>,
    /** Writes the mail without files, for large Outlook mails. */
    val writeSlim: (OutputStream) -> Unit,
    val remoteId: String?,
    val remoteReady: Boolean,
) {
    override fun toString() = "OutgoingMail(redacted)"
}

interface SendSteps {
    suspend fun remote(id: String?, ready: Boolean)

    /** Must return before the mail can reach the server. */
    suspend fun handOver()
}

sealed interface SendResult {
    data object Sent : SendResult

    /** Handed over, but no answer. */
    data object Unclear : SendResult

    /** Certainly not sent; another try may work. Offline does not count as an attempt. */
    data class Later(val offline: Boolean, val notBefore: Long? = null) : SendResult

    data class Refused(val reason: OutboxReason) : SendResult

    data object NeedsLogin : SendResult
}

interface MailSender {
    suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult
}
