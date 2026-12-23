package com.prudii.mail.mail.imap

import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.CancellableSocket
import com.prudii.mail.mail.net.trouble
import java.io.PrintStream
import java.net.Socket
import java.util.Properties
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.angus.mail.iap.CommandFailedException
import org.eclipse.angus.mail.iap.ProtocolException
import org.eclipse.angus.mail.iap.Response
import org.eclipse.angus.mail.imap.protocol.FetchItem
import org.eclipse.angus.mail.imap.protocol.FetchResponse
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol
import org.eclipse.angus.mail.imap.protocol.IMAPResponse

private const val INBOX = "INBOX"

/** The Gmail message id, the same for every copy of a mail in the labels. */
internal const val GMAIL_MESSAGE_ID = "X-GM-MSGID"

/** The Gmail conversation id, the same for every mail of a thread. */
internal const val GMAIL_THREAD_ID = "X-GM-THRID"

private object GmailThreadId : FetchItem(GMAIL_THREAD_ID, null) {
    override fun parseItem(r: FetchResponse): Any = r.readAtom()
}

private object GmailMessageId : FetchItem(GMAIL_MESSAGE_ID, null) {
    // Up to 2^64: as text, a signed number would turn the big ones into something else.
    override fun parseItem(r: FetchResponse): Any = r.readAtom()
}

/** Refusals that pass by themselves: response codes of RFC 5530 and wordings without a code. */
private val TEMPORARY_REFUSALS = listOf(
    "[UNAVAILABLE", "[INUSE", "[SERVERBUG", "[LIMIT",
    "TEMPORAR", "UNAVAILABLE", "TRY AGAIN", "TOO MANY SIMULTANEOUS", "TOO MANY CONNECTIONS",
    "EXCEEDED COMMAND OR BANDWIDTH LIMITS",
)

internal fun isTemporaryRefusal(refusal: CommandFailedException): Boolean {
    val reply = refusal.response?.toString().orEmpty().uppercase()
    return "[AUTHENTICATIONFAILED" !in reply && TEMPORARY_REFUSALS.any { it in reply }
}

/** The protocol on a socket opened elsewhere, which leaves the closing to us. */
internal class ImapWire(socket: Socket) : IMAPProtocol(
    socket.getInputStream(),
    PrintStream(socket.getOutputStream()),
    Properties(),
    false,
) {
    init {
        processGreeting(readResponse())
        if (capabilities.isEmpty()) capability()
    }

    override fun isREV1() = hasCapability("IMAP4rev1")

    // Only Gmail sends this item; for every other server it never shows up.
    override fun getFetchItems(): Array<FetchItem> {
        val known: Array<FetchItem>? = super.getFetchItems()
        return (known ?: emptyArray()) + GmailMessageId + GmailThreadId
    }
}

/** One IMAP connection. Cancelling any call closes the socket and returns at once. */
internal class ImapSession(tls: SSLSocketFactory, private val timeouts: ImapTimeouts) {
    private val socket = CancellableSocket(tls, timeouts.connectMillis, timeouts.readMillis)
    private lateinit var tlsSocket: SSLSocket
    private lateinit var wire: ImapWire

    /** Messages in the selected inbox. */
    @Volatile
    private var messages = 0
    private var idleTag = ""

    /** Connects and logs in, with a single login attempt. */
    suspend fun open(config: ImapConfig) {
        val secret = when (val auth = config.auth) {
            is ImapAuth.Password -> auth.value
            is ImapAuth.OAuth -> withTimeoutOrNull(timeouts.readMillis.toLong()) { auth.token() }
                ?: throw ImapUnavailableException("no token in time")
        }
        blocking {
            socket.connect(config.host, config.port)
            tlsSocket = socket.startTls(config.host, config.port)
            wire = ImapWire(tlsSocket)
            login(config, secret)
            // The abilities may differ after the login.
            wire.capability()
        }
    }

    private fun login(config: ImapConfig, secret: String) {
        try {
            when {
                config.auth is ImapAuth.OAuth ->
                    if (wire.hasCapability("AUTH=XOAUTH2")) {
                        wire.authoauth2(config.user, secret)
                    } else {
                        // Never fall back to LOGIN: it would send the token as a password.
                        throw ImapUnavailableException("no XOAUTH2")
                    }
                wire.hasCapability("AUTH=PLAIN") -> wire.authplain(null, config.user, secret)
                !wire.hasCapability("LOGINDISABLED") -> wire.login(config.user, secret)
                else -> throw ImapUnavailableException("no usable login method")
            }
        } catch (e: CommandFailedException) {
            throw if (isTemporary(e)) ImapUnavailableException("login unavailable") else ImapLoginException(ServerReply.of(replyText(e)))
        }
    }

    /** The words after the status and an optional response code. */
    private fun replyText(refusal: CommandFailedException): String? =
        refusal.response?.rest?.trim()?.replace(Regex("^\\[[^\\]]*\\]\\s*"), "")

    private fun isTemporary(refusal: CommandFailedException) = isTemporaryRefusal(refusal)

    suspend fun inboxState(): FolderState = blocking {
        val status = wire.status(INBOX, arrayOf("UIDVALIDITY", "UIDNEXT", "MESSAGES"))
        if (status == null || status.uidvalidity < 0 || status.uidnext < 0) {
            throw ImapUnavailableException("incomplete status")
        }
        FolderState(status.uidvalidity, status.uidnext, status.total)
    }

    /** Failures do not matter: the work is done. */
    suspend fun logout() = blocking {
        try {
            wire.logout()
        } catch (_: ProtocolException) {
        }
    }

    fun canIdle() = wire.hasCapability("IDLE")

    /** Gmail announces itself with this ability; it is known after the login. */
    fun isGmail() = wire.hasCapability("X-GM-EXT-1")

    /**
     * One blocking exchange with the server. Whatever goes wrong becomes an [ImapException]
     * without a server reply in it.
     */
    suspend fun <T> exchange(call: ImapWire.() -> T): T = blocking {
        try {
            wire.call()
        } catch (e: ImapException) {
            throw e
        } catch (e: Exception) {
            throw ImapUnavailableException(e.javaClass.simpleName, e.trouble())        }
    }

    /** From here on the server reports every new mail on this connection. */
    suspend fun examineInbox() = blocking { messages = maxOf(wire.examine(INBOX).total, 0) }

    /** False if the server does not know IDLE after all. */
    suspend fun startIdle(onNewMail: (isNew: Boolean) -> Unit): Boolean = blocking {
        tlsSocket.soTimeout = timeouts.readMillis
        idleTag = wire.writeCommand("IDLE", null)
        var response = readIdle(onNewMail)
        while (!response.isContinuation && !response.isEndOfIdle()) response = readIdle(onNewMail)
        if (!response.isContinuation && !response.isBAD) throw ImapUnavailableException("IDLE refused")
        response.isContinuation
    }

    /** Reads until the server confirms the end of IDLE. */
    suspend fun awaitIdleEnd(timeoutMillis: Long, onNewMail: (isNew: Boolean) -> Unit) = blocking {
        tlsSocket.soTimeout = timeoutMillis.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        do {
            val response = readIdle(onNewMail)
        } while (!response.isEndOfIdle())
    }

    /** Asks the server to end IDLE. May be called while [awaitIdleEnd] is reading. */
    suspend fun requestIdleEnd() = blocking { wire.idleAbort() }

    private fun readIdle(onNewMail: (isNew: Boolean) -> Unit): Response {
        val response = wire.readResponse()
        if (response.isBYE) throw ImapUnavailableException("server closed")
        if (response is IMAPResponse && response.isUnTagged) {
            when {
                response.keyEquals("EXPUNGE") -> messages--
                response.keyEquals("EXISTS") -> {
                    val isNew = response.number > messages
                    messages = response.number
                    onNewMail(isNew)
                }
            }
        }
        return response
    }

    private fun Response.isEndOfIdle() = isTagged && tag == idleTag

    fun close() = socket.close()

    private suspend fun <T> blocking(call: () -> T): T = socket.blocking(call)
}
