package com.prudii.mail.mail.smtp

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.CancellableSocket
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.util.Base64
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** RFC 5321 allows 512 bytes for a reply line. */
private const val MAX_LINE_BYTES = 2_048
private const val MAX_REPLY_LINES = 100
private const val MAX_REPLY_BYTES = 64 * 1024

/** Never the name of the device. */
private const val EHLO = "EHLO [127.0.0.1]"

/** The password and the token never go into a log or a message. */
sealed interface SmtpAuth {
    class Password(val value: String) : SmtpAuth {
        override fun toString() = "SmtpAuth.Password(redacted)"
    }

    class OAuth(val token: String) : SmtpAuth {
        override fun toString() = "SmtpAuth.OAuth(redacted)"
    }
}

/** The certificate and host name are checked for both kinds of TLS. */
class SmtpConfig(
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val user: String,
    val auth: SmtpAuth,
) {
    override fun toString() = "SmtpConfig(redacted)"
}

interface SmtpClient {
    /** Signs in and leaves; sends nothing. */
    suspend fun check(config: SmtpConfig): CheckResult
}

/** Network, certificate or server trouble. Messages never contain server replies. */
internal class SmtpUnavailableException(
    reason: String,
    val trouble: ConnectionTrouble = ConnectionTrouble.SERVER,
) : IOException(reason)

/** Ends the check with [result]. */
private class Stop(val result: CheckResult, val loginRefused: Boolean = false) : RuntimeException(null, null, false, false)

/** [lines] never go into a log or a message. */
internal class SmtpReply(val code: Int, val lines: List<String>) {
    val text get() = lines.joinToString(" ")
}

/** The line protocol on one socket, with bounds against a broken server. */
internal class SmtpWire(private val socket: Socket) {
    private val input = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()

    /** Set after a failure of the connection: no reply can be expected any more. */
    var broken = false
        private set

    /** The time to wait for the next reply. */
    fun readTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    fun command(line: String): SmtpReply {
        send(line)
        return reply()
    }

    fun send(line: String) = connection {
        output.write("$line\r\n".toByteArray(Charsets.UTF_8))
        output.flush()
    }

    /** Raw bytes of the text of a mail. */
    fun write(bytes: ByteArray, offset: Int, length: Int) = connection { output.write(bytes, offset, length) }

    fun flush() = connection { output.flush() }

    /** Never throws: the result of the check is already decided. */
    fun quit() {
        if (broken) return
        try {
            command("QUIT")
        } catch (_: IOException) {
        }
    }

    fun reply(): SmtpReply {
        val lines = ArrayList<String>()
        var bytes = 0
        var code: Int
        while (true) {
            val line = readLine()
            bytes += line.length
            if (lines.size == MAX_REPLY_LINES || bytes > MAX_REPLY_BYTES) fail("too many lines")
            code = line.take(3).takeIf { it.length == 3 && it.all(Char::isDigit) }?.toInt()
                ?: fail("bad reply")
            val separator = line.getOrNull(3)
            lines += line.drop(4)
            when (separator) {
                '-' -> continue
                ' ', null -> return SmtpReply(code, lines)
                else -> fail("bad reply")
            }
        }
    }

    private fun readLine(): String = connection {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) fail("connection closed")
            if (byte == '\n'.code) break
            if (bytes.size() == MAX_LINE_BYTES) fail("line too long")
            bytes.write(byte)
        }
        bytes.toString("ISO-8859-1").removeSuffix("\r")
    }

    private inline fun <T> connection(call: () -> T): T = try {
        call()
    } catch (e: IOException) {
        broken = true
        throw e
    }

    private fun fail(reason: String): Nothing {
        broken = true
        throw SmtpUnavailableException(reason)
    }
}

/** A connection that is signed in. [size] is the limit the server named with SIZE, if any. */
internal class SmtpOpen(val wire: SmtpWire, val size: Long?)

/** The shared opening of the check and of sending. */
internal sealed interface SmtpOpening {
    class Open(val open: SmtpOpen) : SmtpOpening

    /** The server said no; the connection has been left with QUIT. */
    class Closed(
        val result: CheckResult,
        /** The answer to AUTH was a final no, whatever its number. */
        val loginRefused: Boolean = false,
    ) : SmtpOpening
}

class SocketSmtpClient internal constructor(
    /** Tests pass a factory that trusts their own certificate. */
    private val tls: SSLSocketFactory,
    private val connectMillis: Int = 20_000,
    private val readMillis: Int = 30_000,
) : SmtpClient {
    constructor() : this(SSLSocketFactory.getDefault() as SSLSocketFactory)

    override suspend fun check(config: SmtpConfig): CheckResult {
        val socket = CancellableSocket(tls, connectMillis, readMillis)
        try {
            return socket.blocking { checkSession(socket, config) }
        } catch (e: SmtpUnavailableException) {
            return CheckResult.Failed(e.trouble)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return CheckResult.Failed(e.trouble())
        } finally {
            socket.close()
        }
    }

    private fun checkSession(socket: CancellableSocket, config: SmtpConfig): CheckResult =
        when (val opening = open(socket, config)) {
            is SmtpOpening.Closed -> opening.result
            is SmtpOpening.Open -> {
                opening.open.wire.quit()
                CheckResult.Ok
            }
        }

    /** Connects, secures and signs in. Other failures throw; the caller closes the socket. */
    internal fun open(socket: CancellableSocket, config: SmtpConfig): SmtpOpening {
        val startTls = config.security == MailSecurity.STARTTLS
        val plain = socket.connect(config.host, config.port)
        var wire = SmtpWire(if (startTls) plain else socket.startTls(config.host, config.port))
        try {
            greeting(wire)
            var capabilities = ehlo(wire)
            if (startTls) {
                // Nothing secret goes out unless the server has agreed.
                if ("STARTTLS" !in capabilities) throw Stop(CheckResult.Failed(ConnectionTrouble.NO_ENCRYPTION))
                if (wire.command("STARTTLS").code != 220) {
                    throw Stop(CheckResult.Failed(ConnectionTrouble.NO_ENCRYPTION))
                }
                // A new reader: whatever arrived in plain text after the reply is dropped.
                wire = SmtpWire(socket.startTls(config.host, config.port))
                capabilities = ehlo(wire)
            }
            val result = login(wire, config, mechanisms(capabilities))
            if (result != CheckResult.Ok) throw Stop(result)
            val size = capabilities.firstOrNull { it.startsWith("SIZE:") }?.removePrefix("SIZE:")
                ?.toLongOrNull()?.takeIf { it > 0 }
            return SmtpOpening.Open(SmtpOpen(wire, size))
            // Any other failure cuts the connection without QUIT.
        } catch (e: Stop) {
            wire.quit()
            return SmtpOpening.Closed(e.result, e.loginRefused)
        }
    }

    private fun greeting(wire: SmtpWire) {
        val reply = wire.reply()
        if (reply.code != 220) throw Stop(verdict(reply))
    }

    /** The capability words in upper case, without the host name; AUTH mechanisms as "AUTH:NAME". */
    private fun ehlo(wire: SmtpWire): Set<String> {
        val reply = wire.command(EHLO)
        if (reply.code != 250) throw Stop(verdict(reply))
        val words = HashSet<String>()
        // The first line is the host name.
        for (line in reply.lines.drop(1)) {
            val parts = line.trim().uppercase().split(' ', '=').filter(String::isNotEmpty)
            val name = parts.firstOrNull() ?: continue
            if (name == "AUTH") {
                parts.drop(1).forEach { words += "AUTH:$it" }
            } else {
                words += name
                if (name == "SIZE") parts.getOrNull(1)?.let { words += "SIZE:$it" }
            }
        }
        return words
    }

    private fun mechanisms(capabilities: Set<String>) =
        capabilities.filter { it.startsWith("AUTH:") }.map { it.removePrefix("AUTH:") }.toSet()

    /** One attempt: a refusal is never retried with another mechanism. */
    private fun login(wire: SmtpWire, config: SmtpConfig, offered: Set<String>): CheckResult {
        val auth = config.auth
        val reply = when (auth) {
            is SmtpAuth.Password -> when {
                "PLAIN" in offered -> wire.command("AUTH PLAIN ${base64("\u0000${config.user}\u0000${auth.value}")}")
                "LOGIN" in offered -> {
                    val first = wire.command("AUTH LOGIN")
                    if (first.code != 334) throw refusal(first)
                    val second = wire.command(base64(config.user))
                    if (second.code != 334) throw refusal(second)
                    wire.command(base64(auth.value))
                }
                else -> return CheckResult.Failed(ConnectionTrouble.SERVER)
            }
            is SmtpAuth.OAuth -> {
                if ("XOAUTH2" !in offered) return CheckResult.Failed(ConnectionTrouble.SERVER)
                val first = wire.command("AUTH XOAUTH2 ${base64("user=${config.user}\u0001auth=Bearer ${auth.token}\u0001\u0001")}")
                // The error text comes as a challenge; an empty line makes the server give the final answer.
                if (first.code == 334) wire.command("") else first
            }
        }
        if (reply.code != 235) throw refusal(reply)
        return CheckResult.Ok
    }

    private fun refusal(reply: SmtpReply) = Stop(verdict(reply), loginRefused = reply.code in 500..599)

    private fun verdict(reply: SmtpReply): CheckResult = when (reply.code) {
        in 400..499 -> CheckResult.TryLater
        530, 534, 535, 538 -> CheckResult.LoginRefused(ServerReply.of(reply.text))
        else -> CheckResult.Failed(ConnectionTrouble.SERVER)
    }

    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
}
