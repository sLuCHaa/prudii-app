package com.prudii.mail.mail.pop3

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket

/** RFC 1939 allows 512 bytes for a reply and 70 characters for a UIDL. */
private const val MAX_LINE_BYTES = 2_048

/** For all lines of one reply together. */
internal const val MAX_REPLY_BYTES = 16 * 1024 * 1024

/** A line of a mail is content, not a command reply: base64 without breaks is long. */
private const val MAX_BODY_LINE_BYTES = 16 * 1024 * 1024

/** [text] never goes into a log or a message. */
internal class Pop3Reply(val ok: Boolean, val code: String?, val text: String)

/** The line protocol on one socket, with bounds against a broken server. */
internal class Pop3Wire(socket: Socket) {
    private val input = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()

    /** Set after a failure of the connection: no reply can be expected any more. */
    private var broken = false

    /** A call failed: the session must not end like a normal one. */
    fun markBroken() {
        broken = true
    }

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
        var bytes = 0
        while (true) {
            val line = readLine()
            if (line == ".") return lines
            bytes += line.length
            if (lines.size == limit || bytes > MAX_REPLY_BYTES) fail("too many lines")
            lines += line.removePrefix(".")
        }
    }

    /**
     * The data of a multi-line reply, unstuffed and with CRLF, streamed into [out].
     * False if it is longer than [maxBytes]; the connection is unusable then.
     */
    fun body(out: OutputStream, maxBytes: Long): Boolean {
        val buffer = ByteArray(8_192)
        var used = 0
        var total = 0L
        var lineLength = 0
        var dotted = false
        var cr = false

        // Returns false when [maxBytes] is exceeded.
        fun put(byte: Int): Boolean {
            if (++total > maxBytes) return false
            if (used == buffer.size) {
                out.write(buffer, 0, used)
                used = 0
            }
            buffer[used++] = byte.toByte()
            return true
        }

        while (true) {
            val byte = readByte()
            if (byte == '\n'.code) {
                // A lone "." ends the data.
                if (dotted && lineLength == 0) {
                    out.write(buffer, 0, used)
                    return true
                }
                if (!put('\r'.code) || !put('\n'.code)) return false
                lineLength = 0
                dotted = false
                cr = false
                continue
            }
            if (cr) {
                if (!put('\r'.code)) return false
                lineLength++
                cr = false
            }
            when {
                byte == '\r'.code -> cr = true
                // The first dot of a line is stuffing.
                lineLength == 0 && !dotted && byte == '.'.code -> dotted = true
                else -> {
                    if (!put(byte)) return false
                    lineLength++
                }
            }
            if (lineLength > MAX_BODY_LINE_BYTES) fail("line too long")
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

    /** For a session that deleted: without a reply nobody knows whether the server kept the DELEs. */
    fun quitStrict() {
        if (broken) throw Pop3UnavailableException("session broken")
        send("QUIT")
        if (!reply().ok) fail("quit refused")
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
        return Pop3Reply(ok, code, text)
    }

    private fun readByte(): Int {
        val byte = connection { input.read() }
        if (byte < 0) fail("connection closed")
        return byte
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
        throw Pop3UnavailableException(reason)
    }
}
