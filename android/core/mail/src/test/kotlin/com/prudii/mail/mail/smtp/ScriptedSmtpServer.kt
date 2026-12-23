package com.prudii.mail.mail.smtp

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.imap.TestTls
import java.io.BufferedReader
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Answers with exactly the lines a test wants. Records what the client sent. */
internal class ScriptedSmtpServer(
    private val security: MailSecurity = MailSecurity.TLS,
    private val greeting: String = "220 example.test ready",
    /** The lines after the host name in the answer to EHLO, before TLS. */
    private val capabilities: List<String> =
        if (security == MailSecurity.TLS) listOf("AUTH PLAIN LOGIN") else listOf("STARTTLS"),
    /** The same, after STARTTLS. */
    private val capabilitiesAfterTls: List<String> = listOf("AUTH PLAIN LOGIN"),
    private val starttlsReply: String = "220 go ahead",
    /** Sent in plain text in the same packet as the STARTTLS reply. */
    private val injected: String = "",
    /** The last answer of every login. */
    private val authReply: String = "235 2.7.0 accepted",
    /** XOAUTH2: the server first sends this, expects an empty line and then sends [authReply]. */
    private val oauthChallenge: String? = null,
    /** Answers EHLO with lines that never end. */
    private val floodOnEhlo: Boolean = false,
    /** Replaces the reply to a command line (not to the text of a mail); null keeps the default. */
    private val answers: (String) -> String? = { null },
    /** The connection breaks, without a reply, when this many lines have arrived. */
    private val cutAfterCommands: Int = -1,
    /** The connection breaks after the first line of the text of a mail. */
    private val cutInData: Boolean = false,
    /** The connection breaks when the final dot has arrived. */
    private val cutAfterDot: Boolean = false,
    /** The server reads the final dot and then says nothing, until the client leaves. */
    private val silentAfterDot: Boolean = false,
    private val finalReply: String = "250 2.0.0 queued",
    /** QUIT: the connection breaks without a reply. */
    private val cutOnQuit: Boolean = false,
    /** QUIT: no reply, until the client leaves. */
    private val stallOnQuit: Boolean = false,
    /** RSET: the connection breaks without a reply. */
    private val cutOnReset: Boolean = false,
    /** After the final dot: a reply that goes on and on, one line every so many milliseconds. */
    private val dripAfterDot: Long = 0,
) : AutoCloseable {
    private val server =
        if (security == MailSecurity.TLS) TestTls.serverSocket() else ServerSocket(0)
    private val sockets = CopyOnWriteArrayList<Socket>()

    /** Every line the clients sent. */
    val commands = CopyOnWriteArrayList<String>()

    /** The lines that arrived before TLS was on. */
    val plainCommands = CopyOnWriteArrayList<String>()
    val clientsGone = AtomicInteger()

    /** The texts of the mails the server accepted (answered with 250), with the dots taken back. */
    val mails = CopyOnWriteArrayList<String>()

    /** True from the moment the final dot line has arrived. */
    @Volatile
    var dotSeen = false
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

        fun sendMultiline(lines: List<String>) =
            send(lines.mapIndexed { i, line -> (if (i == lines.lastIndex) "250 " else "250-") + line }.joinToString("\r\n"))
    }

    private fun serve(socket: Socket) {
        try {
            var connection = Connection(socket)
            var secure = security == MailSecurity.TLS
            connection.send(greeting)
            loop@ while (true) {
                val line = connection.reader.readLine() ?: break
                commands += line
                if (!secure) plainCommands += line
                if (cutAfterCommands in 0..commands.size) break
                val override = answers(line)
                when {
                    override != null -> connection.send(override)
                    line == "DATA" -> {
                        connection.send("354 go")
                        val body = StringBuilder()
                        var first = true
                        while (true) {
                            val text = connection.reader.readLine() ?: break@loop
                            if (text == ".") {
                                dotSeen = true
                                if (cutAfterDot) break@loop
                                while (dripAfterDot > 0) {
                                    connection.send("250-wait")
                                    Thread.sleep(dripAfterDot)
                                }
                                if (silentAfterDot) {
                                    connection.reader.read()
                                    break@loop
                                }
                                break
                            }
                            body.append(if (text.startsWith("..")) text.drop(1) else text).append("\r\n")
                            if (first && cutInData) break@loop
                            first = false
                        }
                        connection.send(finalReply)
                        if (finalReply.startsWith("250")) mails += body.toString()
                    }
                    line == "RSET" && cutOnReset -> break@loop
                    line.startsWith("MAIL FROM:") || line.startsWith("RCPT TO:") || line == "RSET" -> connection.send("250 ok")
                    line.startsWith("EHLO") -> when {
                        floodOnEhlo -> while (true) connection.send("250-more")
                        else -> connection.sendMultiline(
                            listOf("example.test") + if (secure && security == MailSecurity.STARTTLS) capabilitiesAfterTls else capabilities,
                        )
                    }
                    line == "STARTTLS" -> {
                        connection.send(starttlsReply + if (injected.isEmpty()) "" else "\r\n$injected")
                        if (starttlsReply.startsWith("220")) {
                            connection = Connection(TestTls.upgrade(socket))
                            secure = true
                        }
                    }
                    line == "AUTH LOGIN" -> {
                        connection.send("334 VXNlcm5hbWU6")
                        connection.reader.readLine()?.let { commands += it }
                        connection.send("334 UGFzc3dvcmQ6")
                        connection.reader.readLine()?.let { commands += it }
                        connection.send(authReply)
                    }
                    line.startsWith("AUTH XOAUTH2") && oauthChallenge != null -> {
                        connection.send(oauthChallenge)
                        connection.reader.readLine()?.let { commands += it }
                        connection.send(authReply)
                    }
                    line.startsWith("AUTH ") -> connection.send(authReply)
                    line == "QUIT" && cutOnQuit -> break@loop
                    line == "QUIT" && stallOnQuit -> {
                        connection.reader.read()
                        break@loop
                    }
                    line == "QUIT" -> {
                        connection.send("221 bye")
                        break
                    }
                    else -> connection.send("502 not implemented")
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
