package com.prudii.mail.mail.imap

import java.io.BufferedReader
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Answers with exactly the lines a test wants, over TLS. */
internal class ScriptedImapServer(
    private val capabilities: String = "IMAP4rev1 IDLE AUTH=PLAIN",
    private val greeting: String? = "* OK ready",
    /** Null: login works. Otherwise the reply without the tag. */
    private val loginReply: String? = null,
    /** Non-null: only these XOAUTH2 tokens are accepted, others get an AUTHENTICATIONFAILED. */
    private val acceptedTokens: Set<String>? = null,
    private val onIdle: Connection.(tag: String) -> Unit = { idleUntilDone(it) },
    /** Asked first with the tag and the whole line; true if it answered. For commands the server has no script for. */
    private val custom: (Connection.(tag: String, line: String) -> Boolean)? = null,
) : AutoCloseable {
    private val server = TestTls.serverSocket()
    private val sockets = CopyOnWriteArrayList<Socket>()

    /** Every line the clients sent. */
    val commands = CopyOnWriteArrayList<String>()
    val clientsGone = AtomicInteger()
    val connections get() = sockets.size
    val port get() = server.localPort

    init {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    sockets += socket
                    thread(isDaemon = true) { serve(socket) }
                }
            } catch (_: IOException) {
                // closed
            }
        }
    }

    inner class Connection(private val socket: Socket) {
        private val reader: BufferedReader = socket.getInputStream().bufferedReader()

        fun send(line: String) = socket.getOutputStream().run {
            write("$line\r\n".toByteArray())
            flush()
        }

        fun read(): String =
            (reader.readLine() ?: throw IOException("client gone")).also { commands += it }

        /** A reply with a literal in the middle: [before] {n}, the bytes, then [after]. */
        fun sendLiteral(before: String, data: ByteArray, after: String) = socket.getOutputStream().run {
            write("$before {${data.size}}\r\n".toByteArray())
            write(data)
            write("$after\r\n".toByteArray())
            flush()
        }

        fun close() = socket.close()

        fun idleUntilDone(tag: String) {
            send("+ idling")
            read()
            send("$tag OK done")
        }
    }

    private fun serve(socket: Socket) {
        try {
            with(Connection(socket)) {
                greeting?.let(::send)
                while (true) answer(read())
            }
        } catch (_: IOException) {
            clientsGone.incrementAndGet()
        }
    }

    private fun Connection.answer(line: String) {
        val words = line.split(' ')
        val tag = words[0]
        if (custom?.invoke(this, tag, line) == true) return
        when (words[1]) {
            "CAPABILITY" -> {
                send("* CAPABILITY $capabilities")
                send("$tag OK done")
            }
            "AUTHENTICATE" -> {
                val hasInitialResponse = words.size > 3
                val response = if (hasInitialResponse) words[3] else {
                    send("+ ")
                    read()
                }
                val token = String(java.util.Base64.getDecoder().decode(response))
                    .substringAfter("auth=Bearer ", "").trimEnd('\u0001')
                val refused = acceptedTokens != null && token !in acceptedTokens
                send("$tag ${if (refused) "NO [AUTHENTICATIONFAILED] bad token" else loginReply ?: "OK in"}")
            }
            "LOGIN" -> send("$tag ${loginReply ?: "OK in"}")
            "EXAMINE" -> {
                send("* 3 EXISTS")
                send("$tag OK [READ-ONLY] done")
            }
            "STATUS" -> {
                send("* STATUS INBOX (UIDVALIDITY 1 UIDNEXT 4 MESSAGES 3)")
                send("$tag OK done")
            }
            "LOGOUT" -> {
                send("* BYE bye")
                send("$tag OK done")
            }
            "IDLE" -> onIdle(tag)
            else -> send("$tag BAD unknown")
        }
    }

    override fun close() {
        server.close()
        sockets.forEach { it.close() }
    }
}
