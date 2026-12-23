package com.prudii.mail.mail.send

import java.io.OutputStream

/** UNKNOWN: offline or no login. No Sent folder at all is MISSING, so "send again" always gets on. */
enum class Lookup { FOUND, MISSING, UNKNOWN }

enum class Filed { DONE, LATER, NO_FOLDER }

/** Where a sent mail is looked for and kept. Nothing of the mail reaches an exception or a log. */
interface SentBox {
    /** False: the kind has nothing to look at, so the app asks at once (POP3). */
    val canLook: Boolean

    suspend fun find(mail: OutgoingMail): Lookup

    suspend fun file(mail: OutgoingMail): Filed
}

private const val BCC_LINE = "Bcc: "
private const val CRLF = "\r\n"

/** The line that tells the sender, later, who was hidden. Empty without hidden recipients. */
internal fun bccPrefix(mail: OutgoingMail): ByteArray {
    val hidden = mail.bcc.map { clean(it) }.filter { it.isNotEmpty() }
    if (hidden.isEmpty()) return ByteArray(0)
    return (BCC_LINE + hidden.joinToString(", ") + CRLF).toByteArray(Charsets.ISO_8859_1)
}

private fun clean(address: String) = address.filter { it.code in 0x20..0x7e }.trim()

/** The size of the copy: the optional Bcc line, then the sent file unchanged. */
internal fun copyLength(mail: OutgoingMail): Long = bccPrefix(mail).size + mail.source.length()

/** Writes the copy to [out]; the sent file itself stays as it is. */
internal fun writeCopy(mail: OutgoingMail, out: OutputStream) {
    out.write(bccPrefix(mail))
    mail.source.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
    }
}

/** The own header of Outlook mails: the part of the Message-ID before the "@", as [MimeBuilder] writes it. */
internal fun ownId(messageId: String): String =
    messageId.filter { it.code in 0x20..0x7e }.removePrefix("<").substringBefore('@')
