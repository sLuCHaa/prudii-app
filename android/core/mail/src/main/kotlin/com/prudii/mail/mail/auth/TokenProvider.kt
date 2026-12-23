package com.prudii.mail.mail.auth

sealed interface TokenResult {
    data class Ok(val token: String) : TokenResult {
        override fun toString() = "Ok(redacted)"
    }

    data object NeedsLogin : TokenResult

    data object Offline : TokenResult
}

enum class TokenUse { GMAIL_IMAP, GRAPH, OUTLOOK_IMAP }

interface TokenProvider {
    suspend fun token(accountId: String, use: TokenUse): TokenResult

    /** The server rejected the last token given out: the next one must be fresh. */
    suspend fun refused(accountId: String, use: TokenUse)
}
