package com.prudii.mail.mail.send

import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphException
import kotlinx.coroutines.CancellationException

/**
 * Outlook files a sent mail itself, so [file] never writes. [find] asks three times, cheapest first: the draft the app
 * sent, the same Message-ID outside the drafts, and the app's own header in the last mails of Sent Items. A draft that
 * is still a draft, or nothing at all, is [Lookup.MISSING].
 */
class GraphSentBox(private val calls: GraphCalls) : SentBox {
    override val canLook = true

    override suspend fun find(mail: OutgoingMail): Lookup = try {
        val account = mail.accountId
        val id = mail.remoteId
        val own = id != null && calls.call(account) { token -> draftState(token, id) }?.isDraft == false
        when {
            own -> Lookup.FOUND
            calls.call(account) { token -> idsByMessageId(token, mail.messageId) }.any { !it.second.isDraft } -> Lookup.FOUND
            calls.call(account) { token -> idsByOwnHeader(token, ownId(mail.messageId)) }.isNotEmpty() -> Lookup.FOUND
            else -> Lookup.MISSING
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: GraphException) {
        Lookup.UNKNOWN
    }

    override suspend fun file(mail: OutgoingMail): Filed = Filed.DONE
}
