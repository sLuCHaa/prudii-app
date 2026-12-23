package com.prudii.mail.mail.check

import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapException
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3UnavailableException
import com.prudii.mail.mail.smtp.SmtpClient
import com.prudii.mail.mail.smtp.SmtpConfig

sealed interface CheckResult {
    data object Ok : CheckResult

    data class LoginRefused(val reply: ServerReply?) : CheckResult

    /** POP3: another program uses the mailbox. */
    data object Locked : CheckResult

    /** The server asks for a break. */
    data object TryLater : CheckResult

    data object NoUidl : CheckResult

    data class Failed(val trouble: ConnectionTrouble) : CheckResult
}

/** One login with the given data, changing nothing on the server. Never logs and never keeps a reply. */
class AccountCheck(
    private val imap: ImapClient,
    private val pop3: Pop3Client,
    private val smtp: SmtpClient,
) {
    suspend fun outgoing(config: SmtpConfig): CheckResult = smtp.check(config)

    suspend fun incoming(config: ImapConfig): CheckResult = try {
        imap.inboxState(config)
        CheckResult.Ok
    } catch (e: ImapLoginException) {
        CheckResult.LoginRefused(e.reply)
    } catch (e: ImapUnavailableException) {
        CheckResult.Failed(e.trouble)
    } catch (_: ImapException) {
        CheckResult.Failed(ConnectionTrouble.SERVER)
    }

    suspend fun incoming(config: Pop3Config): CheckResult = try {
        when (val listing = pop3.list(config)) {
            is Pop3Listing.Uidls -> CheckResult.Ok
            Pop3Listing.InUse -> CheckResult.Locked
            Pop3Listing.TooSoon -> CheckResult.TryLater
            is Pop3Listing.NeedsLogin -> CheckResult.LoginRefused(listing.reply)
        }
    } catch (e: Pop3UnavailableException) {
        if (e.noUidl) CheckResult.NoUidl else CheckResult.Failed(e.trouble)
    }
}
