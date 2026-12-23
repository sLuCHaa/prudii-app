package com.prudii.mail.mail.send

import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.mail.graph.GraphBusyException
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphException
import com.prudii.mail.mail.graph.GraphGoneException
import com.prudii.mail.mail.graph.GraphLoginException
import com.prudii.mail.mail.graph.GraphRefusedException
import com.prudii.mail.mail.graph.GraphStatusException
import com.prudii.mail.mail.graph.GraphUnavailableException
import com.prudii.mail.mail.graph.MIME_LIMIT
import com.prudii.mail.mail.net.ConnectionTrouble
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Sends one mail over Microsoft Graph: a draft is made, filled, and then sent with one single request. The id of the draft is
 * handed to [SendSteps.remote] before [SendSteps.handOver] runs, and the send request is the only one that is never repeated.
 * Everything before it that fails is a certain "not sent". At the send request only the explicit answers count; anything else,
 * also a cancelled coroutine, is [SendResult.Unclear]. Nothing of the server's answers, addresses or names reaches a result
 * or an exception.
 */
class GraphSender(
    private val calls: GraphCalls,
    private val clock: () -> Long = System::currentTimeMillis,
) : MailSender {
    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        val id: String
        try {
            id = prepare(mail, messageId, steps) ?: return SendResult.Sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return if (e is GraphException) before(e) else SendResult.Later(offline = false)
        }
        try {
            steps.handOver()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SendResult.Later(offline = false)
        }
        // From here on a mail may be accepted, whatever happens to this coroutine.
        return try {
            calls.call(mail.accountId) { token -> sendDraft(token, id) }
            SendResult.Sent
        } catch (e: GraphStatusException) {
            atSend(e)
        } catch (e: Exception) {
            SendResult.Unclear
        }
    }

    /** The id of the draft that is ready to send; null when the mail has been sent already. */
    private suspend fun prepare(mail: OutgoingMail, messageId: String, steps: SendSteps): String? {
        val account = mail.accountId
        var id = mail.remoteId
        if (id != null) {
            if (mail.remoteReady) {
                val state = calls.call(account) { token -> draftState(token, id!!) }
                when {
                    state == null -> {
                        steps.remote(null, false)
                        id = null
                    }
                    !state.isDraft -> return null
                    else -> return id
                }
            } else {
                // The app died while the draft was filled: it is not trusted.
                // Only a draft is deleted; a message that is none any more was sent, and the search below finds it.
                val state = calls.call(account) { token -> draftState(token, id!!) }
                if (state?.isDraft == true) dropDraft(account, id)
                steps.remote(null, false)
                id = null
            }
        }
        // A draft left over by a try whose answer was lost.
        for ((found, state) in calls.call(account) { token -> idsByMessageId(token, messageId) }) {
            // Same Message-ID outside the drafts: an earlier try has been sent.
            if (!state.isDraft) return null
            dropDraft(account, found)
        }
        return create(mail, steps)
    }

    private suspend fun dropDraft(account: String, id: String) {
        try {
            calls.call(account) { token -> delete(token, id) }
        } catch (_: GraphGoneException) {
        }
    }

    private suspend fun create(mail: OutgoingMail, steps: SendSteps): String {
        val account = mail.accountId
        if (mail.source.length() <= MIME_LIMIT) {
            val id = calls.call(account) { token -> createDraft(token, mail.source) }
            steps.remote(id, true)
            return id
        }
        val slim = File.createTempFile("slim", ".eml", mail.source.parentFile)
        try {
            slim.outputStream().buffered().use { mail.writeSlim(it) }
            val id = calls.call(account) { token -> createDraft(token, slim) }
            steps.remote(id, false)
            for (file in mail.files) calls.call(account) { token -> addFile(token, id, file) }
            steps.remote(id, true)
            return id
        } finally {
            slim.delete()
        }
    }

    private suspend fun before(e: GraphException): SendResult = when (e) {
        is GraphLoginException -> SendResult.NeedsLogin
        is GraphBusyException -> later(e.retryAfterSeconds)
        is GraphUnavailableException ->
            SendResult.Later(offline = !e.reached && (e.trouble == ConnectionTrouble.UNREACHABLE || e.trouble == ConnectionTrouble.HOST_NOT_FOUND))
        is GraphRefusedException -> when (e.code) {
            413 -> SendResult.Refused(OutboxReason.TOO_LARGE)
            // Timeout, conflict, range, locked, too early: they say nothing about the mail itself.
            408, 409, 412, 416, 423, 425 -> SendResult.Later(offline = false)
            else -> SendResult.Refused(OutboxReason.REJECTED)
        }
        else -> SendResult.Later(offline = false)
    }

    private fun later(seconds: Long?) = SendResult.Later(offline = false, notBefore = seconds?.let { clock() + it.coerceIn(0, 86_400) * 1000 })

    private fun atSend(e: GraphStatusException): SendResult = when (e.code) {
        429 -> later(e.retryAfterSeconds)
        400, 403 -> SendResult.Refused(OutboxReason.REJECTED)
        413 -> SendResult.Refused(OutboxReason.TOO_LARGE)
        else -> SendResult.Unclear
    }
}
