package com.prudii.mail.rules

import java.net.IDN

/** Brings an address from a mail into the plain ASCII form a request needs. */
object PictureUrl {
    /** Tab, line breaks and other control characters go; spaces inside become `%20`; host in punycode; other non-ASCII as UTF-8 percent codes. */
    fun ascii(raw: String): String {
        val s = raw.filter { it.code > 0x1f && it.code != 0x7f }.trim()
        val start = when {
            s.startsWith("//") -> 2
            else -> {
                val i = s.indexOf("://")
                if (i > 0 && s.substring(0, i).all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) i + 3 else -1
            }
        }
        if (start < 0) return encode(s)
        val end = s.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) s.length else it }
        val authority = s.substring(start, end)
        val at = authority.lastIndexOf('@')
        val userinfo = authority.substring(0, at + 1)
        var hostPort = authority.substring(at + 1)
        var port = ""
        val colon = hostPort.lastIndexOf(':')
        if (colon >= 0 && !hostPort.startsWith("[")) {
            port = hostPort.substring(colon)
            hostPort = hostPort.substring(0, colon)
        }
        val host = if (hostPort.any { it.code > 0x7f }) {
            try {
                IDN.toASCII(hostPort, IDN.ALLOW_UNASSIGNED)
            } catch (_: IllegalArgumentException) {
                hostPort
            }
        } else {
            hostPort
        }
        return s.substring(0, start) + encode(userinfo) + host + port + encode(s.substring(end))
    }

    private fun encode(part: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < part.length) {
            val cp = part.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == ' '.code -> out.append("%20")
                cp == '"'.code -> out.append("%22")
                cp < 0x80 -> out.append(cp.toChar())
                else -> String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).forEach { out.append('%').append("%02X".format(it.toInt() and 0xff)) }
            }
        }
        return out.toString()
    }
}
