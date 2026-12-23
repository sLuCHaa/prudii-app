package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.mail.send.MailSender
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.SendResult
import com.prudii.mail.mail.send.SendSteps

/**
 * Writes the outcome of each send into the log as one fixed word. It never writes an address, a
 * subject, an id or the text of an exception.
 */
class LoggedSender(
    private val inner: MailSender,
    private val kindOf: suspend (accountId: String) -> AccountKind?,
    private val log: SyncEvents,
) : MailSender {
    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        val result = inner.send(mail, messageId, steps)
        val word = when (result) {
            is SendResult.Sent -> SyncWord.SENT
            is SendResult.Unclear -> SyncWord.SEND_UNCLEAR
            is SendResult.Refused, is SendResult.NeedsLogin -> SyncWord.SEND_REFUSED
            is SendResult.Later -> SyncWord.SEND_LATER
        }
        try {
            kindOf(mail.accountId)?.let { log.record(it, word) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Logging must not change the outcome of a send.
        }
        return result
    }
}
