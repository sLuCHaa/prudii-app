package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MailSecurity

import com.prudii.mail.mail.imap.TestTls
import java.io.BufferedReader
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Answers with exactly the lines a test wants. */
internal class ScriptedPop3Server(
    private val security: MailSecurity = MailSecurity.TLS,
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
    /** Mails by number, unstuffed with CRLF; RETR and TOP send them dot-stuffed. */
    private val mails: Map<Int, ByteArray> = emptyMap(),
    /** False: the server answers TOP with -ERR. */
    private val knowsTop: Boolean = true,
    /** False: the connection is closed instead of an answer to QUIT. */
    private val answersQuit: Boolean = true,
    /** The connection is cut after this many bytes of a RETR answer. */
    private val cutRetrieveAfter: Int? = null,
) : AutoCloseable {
    private val server =
        if (security == MailSecurity.TLS) TestTls.serverSocket() else ServerSocket(0)
    private val sockets = CopyOnWriteArrayList<Socket>()

    /** Every line the clients sent. */
    val commands = CopyOnWriteArrayList<String>()
    val clientsGone = AtomicInteger()

    /** Bytes of mails sent so far. */
    val sentBytes = AtomicLong()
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

        /** The mail dot-stuffed with the end mark; false if the connection has to be cut after [cutAfter]. */
        fun sendMail(mail: ByteArray, cutAfter: Int?, sent: AtomicLong): Boolean {
            val chunk = java.io.ByteArrayOutputStream()
            var start = 0
            var written = 0
            fun flush(): Boolean {
                val bytes = chunk.toByteArray()
                chunk.reset()
                val allowed = if (cutAfter == null) bytes.size else minOf(bytes.size, cutAfter - written)
                output.write(bytes, 0, allowed)
                output.flush()
                written += allowed
                sent.addAndGet(allowed.toLong())
                return allowed == bytes.size
            }
            while (start < mail.size) {
                var end = start
                while (end < mail.size && mail[end] != '\n'.code.toByte()) end++
                end = minOf(end + 1, mail.size)
                if (mail[start] == '.'.code.toByte()) chunk.write('.'.code)
                chunk.write(mail, start, end - start)
                start = end
                if (chunk.size() >= 65_536 && !flush()) return false
            }
            chunk.write(".\r\n".toByteArray())
            return flush()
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
                    "LIST" -> connection.sendList(mails.map { "${it.key} ${it.value.size}" })
                    "TOP" -> {
                        val mail = mails[line.split(' ').getOrNull(1)?.toIntOrNull()]
                        if (!knowsTop || mail == null) {
                            connection.send("-ERR no")
                        } else {
                            connection.send("+OK")
                            val end = String(mail, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
                            connection.sendMail(mail.copyOf(if (end < 0) mail.size else end + 2), null, sentBytes)
                        }
                    }
                    "RETR" -> {
                        val mail = mails[line.split(' ').getOrNull(1)?.toIntOrNull()]
                        if (mail == null) {
                            connection.send("-ERR no")
                        } else {
                            connection.send("+OK")
                            if (!connection.sendMail(mail, cutRetrieveAfter, sentBytes)) break
                        }
                    }
                    "DELE" -> connection.send("+OK deleted")
                    "QUIT" -> {
                        if (!answersQuit) break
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
