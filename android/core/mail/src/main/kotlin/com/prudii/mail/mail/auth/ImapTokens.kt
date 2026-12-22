package com.prudii.mail.mail.auth

import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble

/** IMAP login with the tokens of this provider; a refused token is reported back to it. */
fun TokenProvider.imapAuth(accountId: String, use: TokenUse): ImapAuth.OAuth =
    ImapAuth.OAuth(accountId, onRefused = { refused(accountId, use) }) {
        when (val result = token(accountId, use)) {
            is TokenResult.Ok -> result.token
            TokenResult.NeedsLogin -> throw ImapLoginException()
            TokenResult.Offline -> throw ImapUnavailableException("no token", ConnectionTrouble.UNREACHABLE)
        }
    }
