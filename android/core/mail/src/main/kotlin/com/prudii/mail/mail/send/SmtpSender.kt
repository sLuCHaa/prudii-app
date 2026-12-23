package com.prudii.mail.mail.send

import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.CancellableSocket
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.smtp.SmtpAuth
import com.prudii.mail.mail.smtp.SmtpConfig
import com.prudii.mail.mail.smtp.SmtpOpening
import com.prudii.mail.mail.smtp.SmtpReply
import com.prudii.mail.mail.smtp.SmtpWire
import com.prudii.mail.mail.smtp.SocketSmtpClient
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** Added to the wait for the final answer, as a limit for the whole of it. */
private const val FINAL_SLACK_MILLIS = 1_000L

/** The result is known by then and not stored yet: the shorter the better. */
private const val QUIT_MILLIS = 3_000

/**
 * Sends one mail over SMTP. The order is fixed: everything up to the text is written first, then [SendSteps.handOver] runs,
 * and only after it returned the final dot goes out. Before the dot every failure is a certain "not sent"; after it, only the
 * answer of the server decides. Nothing of the server's replies, addresses or texts reaches a result or an exception.
 */
class SmtpSender(
    private val login: suspend (accountId: String) -> SmtpConfig?,
    private val tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val connectMillis: Int = 20_000,
    private val readMillis: Int = 30_000,
    /** The wait for the answer to the final dot. */
    private val finalMillis: Int = 5 * 60_000,
    /** The server rejected the OAuth token of the last [login]: the next one must be fresh. */
    private val refused: suspend (accountId: String) -> Unit = {},
) : MailSender {
    private val client = SocketSmtpClient(tls, connectMillis, readMillis)

    override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
        var config = try {
            login(mail.accountId) ?: return SendResult.Refused(OutboxReason.NO_SERVER)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return withoutLogin(e)
        }
        if (!clean(mail.from)) return SendResult.Refused(OutboxReason.REJECTED)
        val recipients = mail.recipients.distinctBy { it.lowercase() }
        if (recipients.isEmpty() || !recipients.all(::clean)) return SendResult.Refused(OutboxReason.RECIPIENT)
        var renewed = false
        while (true) {
            val result = attempt(config, mail, recipients, steps)
            if (result != SendResult.NeedsLogin) return result
            // One more try, only with an OAuth token that really is a new one.
            val old = (config.auth as? SmtpAuth.OAuth)?.token
            if (old == null || renewed) return result
            renewed = true
            val next = try {
                refused(mail.accountId)
                login(mail.accountId) ?: return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return withoutLogin(e)
            }
            if ((next.auth as? SmtpAuth.OAuth)?.token.let { it == null || it == old }) return result
            config = next
        }
    }

    /** No settings or no token right now; nothing has been sent. */
    private fun withoutLogin(e: Exception): SendResult = when (e) {
        is ImapLoginException -> SendResult.NeedsLogin
        is ImapUnavailableException ->
            SendResult.Later(offline = e.trouble == ConnectionTrouble.UNREACHABLE || e.trouble == ConnectionTrouble.HOST_NOT_FOUND)
        else -> SendResult.Later(offline = false)
    }

    private fun clean(address: String) = address.isNotBlank() && address.none { it == '\r' || it == '\n' || it == '<' || it == '>' || it == ' ' }

    private sealed interface Prepared {
        class Done(val result: SendResult) : Prepared
        class Ready(val wire: SmtpWire) : Prepared
    }

    private suspend fun attempt(config: SmtpConfig, mail: OutgoingMail, recipients: List<String>, steps: SendSteps): SendResult {
        val socket = CancellableSocket(tls, connectMillis, readMillis)
        try {
            val prepared = try {
                socket.blocking { prepare(socket, config, mail, recipients) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                return SendResult.Later(offline = e is UnknownHostException || e is ConnectException || e is NoRouteToHostException)
            }
            val wire = when (prepared) {
                is Prepared.Done -> return prepared.result
                is Prepared.Ready -> prepared.wire
            }
            try {
                steps.handOver()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The dot never goes out: the server drops the unfinished mail when the connection closes.
                return SendResult.Later(offline = false)
            }
            // From here on a mail may be accepted, whatever happens to this coroutine.
            val result = try {
                // The limit of the socket starts again with every byte, and a write has none at all.
                withTimeout(finalMillis + FINAL_SLACK_MILLIS) { socket.blocking { finish(wire) } }
            } catch (e: Exception) {
                return SendResult.Unclear
            }
            // The answer is known; leaving politely never changes it.
            try {
                socket.blocking {
                    wire.readTimeout(minOf(readMillis, QUIT_MILLIS))
                    wire.quit()
                }
            } catch (_: Exception) {
            }
            return result
        } finally {
            socket.close()
        }
    }

    private fun prepare(socket: CancellableSocket, config: SmtpConfig, mail: OutgoingMail, recipients: List<String>): Prepared {
        val open = when (val opening = client.open(socket, config)) {
            is SmtpOpening.Closed -> return Prepared.Done(
                if (opening.loginRefused) SendResult.NeedsLogin else opening.result.asSendResult(),
            )
            is SmtpOpening.Open -> opening.open
        }
        val wire = open.wire
        fun done(result: SendResult): Prepared {
            wire.quit()
            return Prepared.Done(result)
        }
        if (open.size != null && mail.source.length() > open.size) return done(SendResult.Refused(OutboxReason.TOO_LARGE))
        val from = wire.command("MAIL FROM:<${mail.from}>")
        if (from.code != 250) return done(beforeText(from.code, recipient = false))
        for (address in recipients) {
            val reply = wire.command("RCPT TO:<$address>")
            if (reply.code != 250 && reply.code != 251) {
                reset(wire)
                return done(beforeText(reply.code, recipient = true))
            }
        }
        val data = wire.command("DATA")
        if (data.code != 354) {
            reset(wire)
            return done(beforeText(data.code, recipient = false))
        }
        writeText(wire, mail)
        return Prepared.Ready(wire)
    }

    /** The server has already answered; one that hangs up now does not change that. */
    private fun reset(wire: SmtpWire) {
        try {
            wire.command("RSET")
        } catch (_: IOException) {
        }
    }

    /** The text with doubled leading dots and a line break at the end. Not flushed with the dot. */
    private fun writeText(wire: SmtpWire, mail: OutgoingMail) {
        val buffer = ByteArray(8 * 1024)
        val chunk = ByteArrayOutputStream(buffer.size * 2)
        var lineStart = true
        var last = '\n'.code
        BufferedInputStream(FileInputStream(mail.source)).use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                chunk.reset()
                for (i in 0 until n) {
                    val b = buffer[i].toInt() and 0xff
                    if (lineStart && b == '.'.code) chunk.write('.'.code)
                    chunk.write(b)
                    lineStart = b == '\n'.code
                    last = b
                }
                wire.write(chunk.toByteArray(), 0, chunk.size())
            }
        }
        if (last != '\n'.code) wire.write("\r\n".toByteArray(), 0, 2)
        wire.flush()
    }

    private fun finish(wire: SmtpWire): SendResult {
        wire.readTimeout(finalMillis)
        wire.send(".")
        val reply = wire.reply()
        return afterDot(reply)
    }

    private fun afterDot(reply: SmtpReply): SendResult = when (reply.code) {
        in 200..299 -> SendResult.Sent
        in 400..499 -> SendResult.Later(offline = false)
        552, 523 -> SendResult.Refused(OutboxReason.TOO_LARGE)
        550, 553 -> SendResult.Refused(OutboxReason.RECIPIENT)
        in 500..599 -> SendResult.Refused(OutboxReason.REJECTED)
        else -> SendResult.Unclear
    }

    private fun beforeText(code: Int, recipient: Boolean): SendResult = when {
        code in 400..499 -> SendResult.Later(offline = false)
        recipient && code in 500..599 -> SendResult.Refused(OutboxReason.RECIPIENT)
        code == 552 || code == 523 -> SendResult.Refused(OutboxReason.TOO_LARGE)
        code in 500..599 -> SendResult.Refused(OutboxReason.REJECTED)
        else -> SendResult.Later(offline = false)
    }

    private fun CheckResult.asSendResult(): SendResult = when (this) {
        is CheckResult.LoginRefused -> SendResult.NeedsLogin
        else -> SendResult.Later(offline = false)
    }
}
