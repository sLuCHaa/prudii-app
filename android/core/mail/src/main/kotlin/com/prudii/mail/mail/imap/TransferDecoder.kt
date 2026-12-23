package com.prudii.mail.mail.imap

import java.io.OutputStream
import java.util.Base64
import java.util.Locale

/**
 * Undoes the transfer encoding of an IMAP part while it is written: the chunks come one after the other and are never
 * held whole. Unknown encodings (7bit, 8bit, binary) pass through. [finish] writes what is still held back.
 */
internal class TransferDecoder(private val out: OutputStream, encoding: String?) : OutputStream() {
    private enum class Kind { BASE64, QUOTED, RAW }

    private val kind = when (encoding?.trim()?.lowercase(Locale.ROOT)) {
        "base64" -> Kind.BASE64
        "quoted-printable" -> Kind.QUOTED
        else -> Kind.RAW
    }

    /** Base64: up to three characters of an unfinished group of four. Quoted-printable: a "=" and what follows it. */
    private val held = ByteArray(4)
    private var heldCount = 0
    private var padded = false

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        when (kind) {
            Kind.RAW -> out.write(b, off, len)
            Kind.BASE64 -> base64(b, off, len)
            Kind.QUOTED -> quoted(b, off, len)
        }
    }

    private fun base64(b: ByteArray, off: Int, len: Int) {
        if (padded) return
        val decoder = Base64.getDecoder()
        val group = ByteArray(4)
        var i = off
        while (i < off + len) {
            val c = b[i++].toInt().toChar()
            val valid = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '='
            if (!valid) continue
            held[heldCount++] = c.code.toByte()
            if (c == '=' && heldCount >= 2) padded = true
            if (heldCount == 4 || padded) {
                held.copyInto(group, 0, 0, heldCount)
                // A short padded group ("QQ=") is completed to four characters.
                for (k in heldCount until 4) group[k] = '='.code.toByte()
                try {
                    out.write(decoder.decode(group))
                } catch (_: IllegalArgumentException) {
                    // A damaged group is skipped; the rest is still written.
                }
                heldCount = 0
                if (padded) return
            }
        }
    }

    private fun quoted(b: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            val c = b[i].toInt() and 0xff
            if (heldCount == 0) {
                if (c == '='.code) held[heldCount++] = c.toByte() else out.write(c)
                continue
            }
            held[heldCount++] = c.toByte()
            val first = held[1].toInt().toChar()
            when {
                // Soft line break: "=\n" or "=\r\n".
                heldCount == 2 && first == '\n' -> heldCount = 0
                heldCount == 2 && first == '\r' -> Unit
                heldCount == 3 && first == '\r' -> {
                    if (held[2].toInt().toChar() != '\n') out.write(held[2].toInt())
                    heldCount = 0
                }
                heldCount == 3 -> {
                    val hi = Character.digit(first, 16)
                    val lo = Character.digit(held[2].toInt().toChar(), 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write(hi * 16 + lo)
                    } else {
                        // Not an escape: the characters stay as they are.
                        out.write('='.code)
                        out.write(held[1].toInt())
                        out.write(held[2].toInt())
                    }
                    heldCount = 0
                }
            }
        }
    }

    /** Writes what the end of the data left unfinished. */
    fun finish() {
        if (kind == Kind.QUOTED) for (i in 0 until heldCount) out.write(held[i].toInt())
        heldCount = 0
        out.flush()
    }

    override fun flush() = out.flush()
}
