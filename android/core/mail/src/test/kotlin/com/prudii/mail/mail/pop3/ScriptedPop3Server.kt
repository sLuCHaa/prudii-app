package com.prudii.mail.mail.pop3

import com.prudii.mail.mail.imap.TestTls
import java.io.BufferedReader
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Answers with exactly the lines a test wants. */
internal class ScriptedPop3Server(
    private val security: Pop3Security = Pop3Security.TLS,
    private val userReply: String = "+OK",
    /** Null: the connection is closed instead of an answer. */
    private val passReply: String? = "+OK",
    /** Null: the server does not know CAPA. */
    private val capabilities: List<String>? = listOf("USER", "UIDL"),
    /** Lines of the UIDL listing as sent. Null: the server does not know UIDL. */
    private val uidlLines: List<String>? = listOf("1 a", "2 b"),
    private val stlsReply: String = "+OK begin TLS",
    /** Sent in plain text in the same packet as the STLS reply. */
    private val injected: String = "",
    private val silentOnUidl: Boolean = false,
) : AutoCloseable {
    private val server =
        if (security == Pop3Security.TLS) TestTls.serverSocket() else ServerSocket(0)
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

    private class Connection(socket: Socket) {
        val reader: BufferedReader = socket.getInputStream().bufferedReader()
        private val output = socket.getOutputStream()

        fun send(text: String) {
            output.write("$text\r\n".toByteArray())
            output.flush()
        }

        fun sendList(lines: List<String>) = send((listOf("+OK") + lines + ".").joinToString("\r\n"))
    }

    private fun serve(socket: Socket) {
        try {
            var connection = Connection(socket)
            connection.send("+OK ready")
            while (true) {
                val line = connection.reader.readLine() ?: break
                commands += line
                when (line.substringBefore(' ')) {
                    "STLS" -> {
                        connection.send(stlsReply + if (injected.isEmpty()) "" else "\r\n$injected")
                        if (stlsReply.startsWith("+OK")) {
                            connection = Connection(TestTls.upgrade(socket))
                        }
                    }
                    "USER" -> connection.send(userReply)
                    "PASS" -> connection.send(passReply ?: break)
                    "CAPA" -> capabilities?.let(connection::sendList) ?: connection.send("-ERR unknown")
                    "UIDL" -> if (!silentOnUidl) {
                        uidlLines?.let(connection::sendList) ?: connection.send("-ERR unknown")
                    }
                    "QUIT" -> {
                        connection.send("+OK bye")
                        break
                    }
                    else -> connection.send("-ERR unknown")
                }
            }
        } catch (_: IOException) {
            // the client is gone
        }
        clientsGone.incrementAndGet()
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    override fun close() {
        server.close()
        sockets.forEach { it.close() }
    }
}
