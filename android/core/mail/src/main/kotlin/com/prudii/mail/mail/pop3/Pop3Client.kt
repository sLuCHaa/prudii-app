package com.prudii.mail.mail.pop3

import com.prudii.mail.mail.net.CancellableSocket
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** RFC 1939 allows 512 bytes for a reply and 70 characters for a UIDL. */
private const val MAX_LINE_BYTES = 2_048
private const val MAX_CAPA_LINES = 100
private const val MAX_UIDL_LINES = 100_000

enum class Pop3Security { TLS, STARTTLS }

/** The certificate and host name are checked for both kinds of TLS. */
data class Pop3Config(
    val host: String,
    val port: Int,
    val security: Pop3Security,
    val user: String,
    val password: String,
) {
    override fun toString() = "Pop3Config(redacted)"
}

/** Finds the server settings of an account; null if it has none for POP3. */
fun interface Pop3ConfigLookup {
    suspend fun config(accountId: String): Pop3Config?
}

sealed interface Pop3Listing {
    /** [loginDelaySeconds] is what the server asks to wait between two logins. */
    data class Uidls(val values: List<String>, val loginDelaySeconds: Int?) : Pop3Listing

    /** Another client holds the mailbox. */
    data object InUse : Pop3Listing

    /** The last login was too short ago. */
    data object TooSoon : Pop3Listing

    data object NeedsLogin : Pop3Listing
}

/** Network, certificate or server trouble. Messages never contain server replies. */
class Pop3UnavailableException(
    reason: String,
    val trouble: ConnectionTrouble = ConnectionTrouble.SERVER,
) : IOException(reason)

interface Pop3Client {
    /** One session that changes nothing in the mailbox. Throws [Pop3UnavailableException]. */
    suspend fun list(config: Pop3Config): Pop3Listing
}

class SocketPop3Client internal constructor(
    /** Tests pass a factory that trusts their own certificate. */
    private val tls: SSLSocketFactory,
    private val connectMillis: Int = 20_000,
    private val readMillis: Int = 30_000,
) : Pop3Client {
    constructor() : this(SSLSocketFactory.getDefault() as SSLSocketFactory)

    override suspend fun list(config: Pop3Config): Pop3Listing {
        // A line break would smuggle in further commands.
        if (listOf(config.user, config.password).any { '\r' in it || '\n' in it }) {
            return Pop3Listing.NeedsLogin
        }
        val socket = CancellableSocket(tls, connectMillis, readMillis)
        try {
            return socket.blocking { session(socket, config) }
        } catch (e: Pop3UnavailableException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw Pop3UnavailableException(e.javaClass.simpleName, e.trouble())
        } finally {
            socket.close()
        }
    }

    private fun session(socket: CancellableSocket, config: Pop3Config): Pop3Listing {
        val plain = socket.connect(config.host, config.port)
        val startTls = config.security == Pop3Security.STARTTLS
        var wire = Pop3Wire(if (startTls) plain else socket.startTls(config.host, config.port))
        wire.greeting()
        if (startTls) {
            if (!wire.command("STLS").ok) {
                wire.quit()
                throw Pop3UnavailableException("no STLS", ConnectionTrouble.NO_ENCRYPTION)
            }
            // A new reader: whatever arrived in plain text after the STLS reply is dropped.
            wire = Pop3Wire(socket.startTls(config.host, config.port))
        }
        try {
            return transaction(wire, config)
        } finally {
            wire.quit()
        }
    }

    private fun transaction(wire: Pop3Wire, config: Pop3Config): Pop3Listing {
        var reply = wire.command("USER ${config.user}")
        if (reply.ok) reply = wire.command("PASS ${config.password}")
        if (!reply.ok) return refusedLogin(reply.code)

        val delay = if (wire.command("CAPA").ok) loginDelay(wire.lines(MAX_CAPA_LINES)) else null
        if (!wire.command("UIDL").ok) throw Pop3UnavailableException("no UIDL")
        val uidls = wire.lines(MAX_UIDL_LINES).map {
            it.split(' ').getOrNull(1)?.takeIf(String::isNotEmpty)
                ?: throw Pop3UnavailableException("bad reply")
        }
        return Pop3Listing.Uidls(uidls, delay)
    }

    /** Response codes of RFC 2449 and RFC 3206. Without one, the login itself is wrong. */
    private fun refusedLogin(code: String?): Pop3Listing = when {
        code == "IN-USE" -> Pop3Listing.InUse
        code == "LOGIN-DELAY" -> Pop3Listing.TooSoon
        code?.startsWith("SYS/") == true -> throw Pop3UnavailableException("login unavailable")
        else -> Pop3Listing.NeedsLogin
    }

    private fun loginDelay(capabilities: List<String>): Int? = capabilities
        .map { it.split(' ') }
        .firstOrNull { it[0].equals("LOGIN-DELAY", ignoreCase = true) }
        ?.getOrNull(1)
        ?.toLongOrNull()
        ?.coerceIn(0, Int.MAX_VALUE.toLong())
        ?.toInt()
}

private class Pop3Reply(val ok: Boolean, val code: String?)

/** The line protocol on one socket, with bounds against a broken server. */
private class Pop3Wire(socket: Socket) {
    private val input = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()

    /** Set after a failure of the connection: no reply can be expected any more. */
    private var broken = false

    fun greeting() {
        if (!reply().ok) {
            quit()
            throw Pop3UnavailableException("server refused")
        }
    }

    fun command(line: String): Pop3Reply {
        send(line)
        return reply()
    }

    /** The lines of a multi-line reply, without the dot stuffing. */
    fun lines(limit: Int): List<String> {
        val lines = ArrayList<String>()
        while (true) {
            val line = readLine()
            if (line == ".") return lines
            if (lines.size == limit) fail("too many lines")
            lines += line.removePrefix(".")
        }
    }

    /** Never throws: the result of the session is already decided. */
    fun quit() {
        try {
            send("QUIT")
            if (!broken) readLine()
        } catch (_: IOException) {
        }
    }

    private fun send(line: String) = connection {
        output.write("$line\r\n".toByteArray())
        output.flush()
    }

    private fun reply(): Pop3Reply {
        val words = readLine().split(' ', limit = 2)
        val ok = when (words[0]) {
            "+OK" -> true
            "-ERR" -> false
            else -> fail("bad reply")
        }
        val text = words.getOrElse(1) { "" }
        val code = if (text.startsWith('[') && ']' in text) {
            text.substring(1, text.indexOf(']')).uppercase()
        } else {
            null
        }
        return Pop3Reply(ok, code)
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

    private fun <T> connection(call: () -> T): T = try {
        call()
    } catch (e: IOException) {
        broken = true
        throw e
    }

    private fun fail(reason: String): Nothing {
        broken = true
        throw Pop3UnavailableException(reason)
    }
}
