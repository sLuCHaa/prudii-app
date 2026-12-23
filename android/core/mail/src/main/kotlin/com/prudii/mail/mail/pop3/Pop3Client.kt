package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MailSecurity

import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.CancellableSocket
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_CAPA_LINES = 100
private const val MAX_UIDL_LINES = 100_000
private const val MAX_LIST_LINES = 100_000


private const val CREDENTIAL = "(password|passwd|user ?name|user|credentials?|login)"
private const val MAILBOX = "(mail ?box|mail ?drop)"
private const val HELD = "(lock|locked|in use|busy)"

private val WRONG_LOGIN = wording(
    "\\b(wrong|invalid|incorrect|bad|unknown)\\b[^.]{0,40}\\b$CREDENTIAL\\b" +
        "|\\b$CREDENTIAL\\b[^.]{0,40}\\b(wrong|invalid|incorrect|unknown|not accepted)\\b" +
        "|\\bauth(entication|entification|orization)?\\b[^.]{0,20}\\b(fail|error)",
)

/** A locked account is not a locked mailbox, even if one sentence has both words. */
private val ACCOUNT_CLOSED = wording(
    "\\baccount\\b((?!$MAILBOX)[^.]){0,40}\\b(locked|disabled|suspended|blocked)\\b" +
        "|\\b(locked|disabled|suspended|blocked) account\\b",
)
private val MAILBOX_IN_USE =
    wording("\\b$MAILBOX\\b.{0,40}\\b$HELD\\b|\\b$HELD\\b.{0,40}\\b$MAILBOX\\b")
private val LOGIN_TOO_SOON = wording(
    "\\btoo (many|frequent)\\b.{0,40}\\blog-?(in|on)s?\\b" +
        "|\\blog-?(in|on)s?\\b.{0,40}\\btoo (many|frequent|frequently|often|soon)\\b",
)
/** A fault of the server that says so; it wins over the wording of a failed login. */
private val SERVER_FAULT = wording(
    "\\btemporar\\w* auth\\w*[^.]{0,20}\\b(fail|error)" +
        "|\\binternal (server )?error\\b|\\b(service|server|backend)\\b[^.]{0,20}\\bunavailable\\b",
)
private val TEMPORARY = wording("\\btemporar|\\btry(ing)? again\\b")

private fun wording(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

/** The certificate and host name are checked for both kinds of TLS. */
data class Pop3Config(
    val host: String,
    val port: Int,
    val security: MailSecurity,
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

    /** [reply] is what the server said; only for the screen. All of these are equal. */
    class NeedsLogin(val reply: ServerReply? = null) : Pop3Listing {
        override fun equals(other: Any?) = other is NeedsLogin
        override fun hashCode() = 1
        override fun toString() = "NeedsLogin"
    }
}

/** Network, certificate or server trouble. Messages never contain server replies. */
class Pop3UnavailableException(
    reason: String,
    val trouble: ConnectionTrouble = ConnectionTrouble.SERVER,
    /** The server does not know UIDL. */
    val noUidl: Boolean = false,
) : IOException(reason)

/** [uidl] never goes into a log or a message. */
data class Pop3Item(val number: Int, val uidl: String) {
    override fun toString() = "Pop3Item(redacted)"
}

interface Pop3Session {
    /** In server order; the highest number is the newest. */
    val items: List<Pop3Item>
    val loginDelaySeconds: Int?
    suspend fun sizes(): Map<Int, Long>

    /** Headers only; null if the server has no TOP. */
    suspend fun headers(number: Int): ByteArray?

    /** Writes the unstuffed mail with CRLF. False: larger than [maxBytes]; the session is over then. */
    suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean
    suspend fun delete(number: Int)
}

sealed interface Pop3Outcome<out T> {
    data class Done<T>(val value: T) : Pop3Outcome<T>

    /** [why] is InUse, TooSoon or NeedsLogin. */
    data class Stopped(val why: Pop3Listing) : Pop3Outcome<Nothing>
}

interface Pop3Client {
    /** One session that changes nothing in the mailbox. Throws [Pop3UnavailableException]. */
    suspend fun list(config: Pop3Config): Pop3Listing

    /**
     * QUIT only if [work] returns; on any exception the connection is cut, so the server drops
     * every DELE. A QUIT without a reply throws [Pop3UnavailableException]: the caller does not
     * know whether anything was deleted.
     */
    suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T>
}

private suspend fun <R> guarded(block: suspend () -> R): R = try {
    block()
} catch (e: Pop3UnavailableException) {
    throw e
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    throw Pop3UnavailableException(e.javaClass.simpleName, e.trouble())
}

private fun hasLineBreak(config: Pop3Config) =
    listOf(config.user, config.password).any { '\r' in it || '\n' in it }

private sealed interface Opened {
    class Refused(val why: Pop3Listing) : Opened
    class Ready(val wire: Pop3Wire, val items: List<Pop3Item>, val delay: Int?) : Opened
}

private class WireSession(
    private val socket: CancellableSocket,
    private val wire: Pop3Wire,
    override val items: List<Pop3Item>,
    override val loginDelaySeconds: Int?,
) : Pop3Session {
    /** Set when the connection must be cut instead of closed with QUIT. */
    var over = false
        private set

    /** A call failed, even if the work caught it. */
    var failed = false
        private set

    override suspend fun sizes(): Map<Int, Long> = call {
        if (!wire.command("LIST").ok) throw Pop3UnavailableException("no LIST")
        wire.lines(MAX_LIST_LINES).associate {
            val words = it.split(' ')
            val number = words.getOrNull(0)?.toIntOrNull()
            val size = words.getOrNull(1)?.toLongOrNull()
            if (number == null || size == null) throw Pop3UnavailableException("bad reply")
            number to size
        }
    }

    override suspend fun headers(number: Int): ByteArray? = call {
        if (!wire.command("TOP $number 0").ok) return@call null
        val out = ByteArrayOutputStream()
        if (!wire.body(out, MAX_REPLY_BYTES.toLong())) throw Pop3UnavailableException("too many lines")
        out.toByteArray()
    }

    override suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean = call {
        if (!wire.command("RETR $number").ok) throw Pop3UnavailableException("retrieve refused")
        val complete = wire.body(into, maxBytes)
        if (!complete) over = true
        complete
    }

    override suspend fun delete(number: Int) = call {
        if (!wire.command("DELE $number").ok) throw Pop3UnavailableException("delete refused")
    }

    private suspend fun <R> call(block: () -> R): R {
        check(!over) { "session is over" }
        try {
            return guarded { socket.blocking(block) }
        } catch (e: Throwable) {
            // Whoever catches this must not get a normal end: no QUIT, and the session throws.
            over = true
            failed = true
            wire.markBroken()
            throw e
        }
    }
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
        if (hasLineBreak(config)) {
            return Pop3Listing.NeedsLogin()
        }
        val socket = CancellableSocket(tls, connectMillis, readMillis)
        try {
            return socket.blocking { listSession(socket, config) }
        } catch (e: Pop3UnavailableException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw Pop3UnavailableException(e.javaClass.simpleName, e.trouble())
        } finally {
            socket.close()
        }
    }

    override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> {
        if (hasLineBreak(config)) return Pop3Outcome.Stopped(Pop3Listing.NeedsLogin())
        val socket = CancellableSocket(tls, connectMillis, readMillis)
        try {
            val ready = when (val opened = guarded { socket.blocking { open(socket, config) } }) {
                is Opened.Refused -> return Pop3Outcome.Stopped(opened.why)
                is Opened.Ready -> opened
            }
            val session = WireSession(socket, ready.wire, ready.items, ready.delay)
            // An exception of work skips QUIT: closing the socket makes the server drop every DELE.
            val value = work(session)
            if (session.failed) throw Pop3UnavailableException("call failed")
            if (!session.over) guarded { socket.blocking { ready.wire.quitStrict() } }
            return Pop3Outcome.Done(value)
        } finally {
            socket.close()
        }
    }

    private fun open(socket: CancellableSocket, config: Pop3Config): Opened {
        val wire = connect(socket, config)
        try {
            var reply = wire.command("USER ${config.user}")
            if (reply.ok) reply = wire.command("PASS ${config.password}")
            if (!reply.ok) {
                val why = refusedLogin(reply)
                wire.quit()
                return Opened.Refused(why)
            }
            val delay = if (wire.command("CAPA").ok) loginDelay(wire.lines(MAX_CAPA_LINES)) else null
            if (!wire.command("UIDL").ok) throw Pop3UnavailableException("no UIDL", noUidl = true)
            val items = wire.lines(MAX_UIDL_LINES).map {
                val words = it.split(' ')
                val number = words.getOrNull(0)?.toIntOrNull()
                val uidl = words.getOrNull(1)?.takeIf(String::isNotEmpty)
                if (number == null || uidl == null) throw Pop3UnavailableException("bad reply")
                Pop3Item(number, uidl)
            }
            return Opened.Ready(wire, items, delay)
        } catch (e: Exception) {
            wire.quit()
            throw e
        }
    }

    private fun listSession(socket: CancellableSocket, config: Pop3Config): Pop3Listing {
        val wire = connect(socket, config)
        try {
            return transaction(wire, config)
        } finally {
            wire.quit()
        }
    }

    private fun connect(socket: CancellableSocket, config: Pop3Config): Pop3Wire {
        val plain = socket.connect(config.host, config.port)
        val startTls = config.security == MailSecurity.STARTTLS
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
        return wire
    }

    private fun transaction(wire: Pop3Wire, config: Pop3Config): Pop3Listing {
        var reply = wire.command("USER ${config.user}")
        if (reply.ok) reply = wire.command("PASS ${config.password}")
        if (!reply.ok) return refusedLogin(reply)

        val delay = if (wire.command("CAPA").ok) loginDelay(wire.lines(MAX_CAPA_LINES)) else null
        if (!wire.command("UIDL").ok) throw Pop3UnavailableException("no UIDL", noUidl = true)
        val uidls = wire.lines(MAX_UIDL_LINES).map {
            it.split(' ').getOrNull(1)?.takeIf(String::isNotEmpty)
                ?: throw Pop3UnavailableException("bad reply")
        }
        return Pop3Listing.Uidls(uidls, delay)
    }

    private fun login(reply: Pop3Reply) =
        Pop3Listing.NeedsLogin(ServerReply.of(reply.text.replace(Regex("^\\[[^\\]]*\\]\\s*"), "")))

    /** Response codes of RFC 2449 and RFC 3206; many servers only use words. */
    private fun refusedLogin(reply: Pop3Reply): Pop3Listing = when {
        reply.code == "IN-USE" -> Pop3Listing.InUse
        reply.code == "LOGIN-DELAY" -> Pop3Listing.TooSoon
        reply.code?.startsWith("SYS/") == true -> throw Pop3UnavailableException("login unavailable")
        reply.code == "AUTH" -> login(reply)
        SERVER_FAULT in reply.text -> throw Pop3UnavailableException("login unavailable")
        // Before the temporary wordings: "wrong password, try again" does not pass by itself.
        WRONG_LOGIN in reply.text || ACCOUNT_CLOSED in reply.text -> login(reply)
        MAILBOX_IN_USE in reply.text -> Pop3Listing.InUse
        LOGIN_TOO_SOON in reply.text -> Pop3Listing.TooSoon
        TEMPORARY in reply.text -> throw Pop3UnavailableException("login unavailable")
        else -> login(reply)
    }

    private fun loginDelay(capabilities: List<String>): Int? = capabilities
        .map { it.split(' ') }
        .firstOrNull { it[0].equals("LOGIN-DELAY", ignoreCase = true) }
        ?.getOrNull(1)
        ?.toLongOrNull()
        ?.coerceIn(0, Int.MAX_VALUE.toLong())
        ?.toInt()
}
