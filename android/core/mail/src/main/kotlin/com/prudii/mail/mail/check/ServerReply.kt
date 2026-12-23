package com.prudii.mail.mail.check

private const val MAX_REPLY_CHARACTERS = 200

/** What a server said to a refused login. Only for the screen: never logged, never stored. */
class ServerReply private constructor(val text: String) {
    override fun toString() = "ServerReply(redacted)"

    override fun equals(other: Any?) = other is ServerReply && other.text == text

    override fun hashCode() = text.hashCode()

    companion object {
        /** No control characters, 200 characters at most; null if nothing is left. */
        fun of(raw: String?): ServerReply? {
            val cleaned = raw.orEmpty().filterNot { it.isISOControl() }.trim()
            val cut = cleaned.take(MAX_REPLY_CHARACTERS).let {
                // Never half of a surrogate pair.
                if (it.isNotEmpty() && it.last().isHighSurrogate()) it.dropLast(1) else it
            }.trim()
            return cut.takeIf { it.isNotEmpty() }?.let(::ServerReply)
        }
    }
}
