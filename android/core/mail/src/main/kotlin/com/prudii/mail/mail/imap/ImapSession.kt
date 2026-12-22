package com.prudii.mail.mail.imap

import java.io.IOException
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.Properties
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.angus.mail.iap.CommandFailedException
import org.eclipse.angus.mail.iap.ProtocolException
import org.eclipse.angus.mail.iap.Response
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol
import org.eclipse.angus.mail.imap.protocol.IMAPResponse

private const val INBOX = "INBOX"

/** Refusals that pass by themselves: response codes of RFC 5530 and wordings without a code. */
private val TEMPORARY_REFUSALS = listOf(
    "[UNAVAILABLE", "[INUSE", "[SERVERBUG", "[LIMIT",
    "TEMPORAR", "UNAVAILABLE", "TRY AGAIN", "TOO MANY SIMULTANEOUS", "TOO MANY CONNECTIONS",
)

/** Outlives its caller, so that a blocked call never holds up a cancelled coroutine. */
private val blockingCalls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** The protocol on a socket opened elsewhere, which leaves the closing to us. */
private class ImapWire(socket: Socket) : IMAPProtocol(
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
}

/** One IMAP connection. Cancelling any call closes the socket and returns at once. */
internal class ImapSession(private val tls: SSLSocketFactory, private val timeouts: ImapTimeouts) {
    private val lock = Any()

    // Both guarded by lock.
    private var closed = false
    private var tcpSocket: Socket? = null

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
            connect(config.host, config.port)
            wire = ImapWire(tlsSocket)
            login(config, secret)
            // The abilities may differ after the login.
            wire.capability()
        }
    }

    private fun connect(host: String, port: Int) {
        val socket = Socket()
        synchronized(lock) {
            if (closed) throw SocketException("closed")
            tcpSocket = socket
        }
        socket.connect(InetSocketAddress(host, port), timeouts.connectMillis)
        socket.soTimeout = timeouts.readMillis
        tlsSocket = tls.createSocket(socket, host, port, true) as SSLSocket
        // Without this, Java accepts a valid certificate of any other host.
        tlsSocket.sslParameters =
            tlsSocket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        tlsSocket.soTimeout = timeouts.readMillis
        tlsSocket.startHandshake()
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
            throw if (isTemporary(e)) ImapUnavailableException("login unavailable") else ImapLoginException()
        }
    }

    private fun isTemporary(refusal: CommandFailedException): Boolean {
        val reply = refusal.response?.toString().orEmpty().uppercase()
        return "[AUTHENTICATIONFAILED" !in reply && TEMPORARY_REFUSALS.any { it in reply }
    }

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

    /** From here on the server reports every new mail on this connection. */
    suspend fun examineInbox() = blocking { messages = maxOf(wire.examine(INBOX).total, 0) }

    /** False if the server does not know IDLE after all. */
    suspend fun startIdle(onNewMail: () -> Unit): Boolean = blocking {
        tlsSocket.soTimeout = timeouts.readMillis
        idleTag = wire.writeCommand("IDLE", null)
        var response = readIdle(onNewMail)
        while (!response.isContinuation && !response.isEndOfIdle()) response = readIdle(onNewMail)
        if (!response.isContinuation && !response.isBAD) throw ImapUnavailableException("IDLE refused")
        response.isContinuation
    }

    /** Reads until the server confirms the end of IDLE. */
    suspend fun awaitIdleEnd(timeoutMillis: Long, onNewMail: () -> Unit) = blocking {
        tlsSocket.soTimeout = timeoutMillis.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        do {
            val response = readIdle(onNewMail)
        } while (!response.isEndOfIdle())
    }

    /** Asks the server to end IDLE. May be called while [awaitIdleEnd] is reading. */
    suspend fun requestIdleEnd() = blocking { wire.idleAbort() }

    private fun readIdle(onNewMail: () -> Unit): Response {
        val response = wire.readResponse()
        if (response.isBYE) throw ImapUnavailableException("server closed")
        if (response is IMAPResponse && response.isUnTagged) {
            when {
                response.keyEquals("EXPUNGE") -> messages--
                response.keyEquals("EXISTS") -> {
                    val isNew = response.number > messages
                    messages = response.number
                    if (isNew) onNewMail()
                }
            }
        }
        return response
    }

    private fun Response.isEndOfIdle() = isTagged && tag == idleTag

    /** The TCP socket, not the TLS one: closing that could wait for a blocked read or write. */
    fun close() {
        val socket = synchronized(lock) {
            closed = true
            tcpSocket
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private suspend fun <T> blocking(call: () -> T): T {
        val result = blockingCalls.async { call() }
        try {
            return result.await()
        } catch (e: CancellationException) {
            close()
            throw e
        }
    }
}
