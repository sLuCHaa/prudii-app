package com.prudii.mail.mail.auth

import com.prudii.mail.data.AccountKind

data class TokenAccount(val kind: AccountKind, val user: String, val loginId: String?) {
    override fun toString() = "TokenAccount($kind, redacted)"
}

/** Routes each account to the sign-in that issued it. Anything that does not fit needs a new login. */
class AccountTokens(
    private val find: (String) -> TokenAccount?,
    private val google: GoogleAuth,
    private val microsoft: MicrosoftAuth,
) : TokenProvider {
    override suspend fun token(accountId: String, use: TokenUse): TokenResult {
        val account = find(accountId) ?: return TokenResult.NeedsLogin
        return when {
            account.kind == AccountKind.GMAIL && use == TokenUse.GMAIL_IMAP -> google.token(account.user)
            account.kind == AccountKind.OUTLOOK && use != TokenUse.GMAIL_IMAP ->
                account.loginId?.let { microsoft.token(it, use) } ?: TokenResult.NeedsLogin
            else -> TokenResult.NeedsLogin
        }
    }

    override suspend fun refused(accountId: String, use: TokenUse) {
        val account = find(accountId) ?: return
        when {
            account.kind == AccountKind.GMAIL && use == TokenUse.GMAIL_IMAP -> google.refused(account.user)
            account.kind == AccountKind.OUTLOOK && use != TokenUse.GMAIL_IMAP ->
                account.loginId?.let { microsoft.refused(it, use) }
        }
    }
}
