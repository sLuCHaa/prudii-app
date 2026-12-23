package com.prudii.mail.mail.check

import com.prudii.mail.mail.graph.GraphBusyException
import com.prudii.mail.mail.graph.GraphException
import com.prudii.mail.mail.graph.GraphGoneException
import com.prudii.mail.mail.graph.GraphLoginException
import com.prudii.mail.mail.graph.GraphMailClient
import com.prudii.mail.mail.graph.GraphRefusedException
import com.prudii.mail.mail.graph.GraphUnavailableException
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.ConnectionTrouble

sealed interface MailboxResult {
    data object Ok : MailboxResult

    data object NoMailbox : MailboxResult

    data class Failed(val result: CheckResult) : MailboxResult
}

/** For a fresh sign-in, before anything is saved. Nothing here logs or keeps an address or a token. */
class MailboxCheck(
    private val graph: GraphMailClient,
    private val check: AccountCheck,
    private val gmailHost: String = "imap.gmail.com",
    private val gmailPort: Int = 993,
) {
    suspend fun outlook(token: String): MailboxResult = try {
        if (graph.wellKnown(token, listOf("inbox")).isEmpty()) MailboxResult.NoMailbox else MailboxResult.Ok
    } catch (_: GraphRefusedException) {
        MailboxResult.NoMailbox
    } catch (_: GraphGoneException) {
        MailboxResult.NoMailbox
    } catch (_: GraphLoginException) {
        MailboxResult.Failed(CheckResult.LoginRefused(null))
    } catch (e: GraphUnavailableException) {
        MailboxResult.Failed(CheckResult.Failed(e.trouble))
    } catch (_: GraphBusyException) {
        MailboxResult.Failed(CheckResult.Failed(ConnectionTrouble.SERVER))
    } catch (_: GraphException) {
        MailboxResult.Failed(CheckResult.Failed(ConnectionTrouble.SERVER))
    }

    suspend fun gmail(email: String, token: String): MailboxResult {
        val config = ImapConfig(gmailHost, gmailPort, email, ImapAuth.OAuth(email) { token })
        return when (val result = check.incoming(config)) {
            CheckResult.Ok -> MailboxResult.Ok
            else -> MailboxResult.Failed(result)
        }
    }
}
