package com.prudii.mail.proto

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialsUnavailableException
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.GraphClient
import com.prudii.mail.mail.graph.GraphStateStore
import com.prudii.mail.mail.graph.OutlookProbe
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapProbe
import com.prudii.mail.mail.imap.ImapStateStore
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Probe
import com.prudii.mail.mail.pop3.Pop3StateStore
import com.prudii.mail.mail.pop3.Pop3UnavailableException
import com.prudii.mail.sync.SyncPauseStore
import com.prudii.mail.sync.SyncWord
import com.prudii.mail.sync.isTimeLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** How the last fetch of an account ended, for the screen. */
sealed interface FetchOutcome {
    data class Ok(val newMails: Int) : FetchOutcome
    data object LoginRejected : FetchOutcome
    data object PasswordMissing : FetchOutcome

    /** The Keystore does not work at the moment. */
    data object PasswordUnavailable : FetchOutcome

    /** The server asked for a break. */
    data object Waiting : FetchOutcome

    /** A time limit ended it. */
    data object TimedOut : FetchOutcome
    data class Failed(val trouble: ConnectionTrouble) : FetchOutcome
}

/** Picks the probe for the kind of account and remembers what to tell the user. */
class AccountSyncer(
    private val accounts: ProtoAccountStore,
    private val logins: AccountLogins,
    private val imapClient: ImapClient,
    private val pop3Client: Pop3Client,
    private val imapStates: ImapStateStore,
    private val pop3States: Pop3StateStore,
    private val pauses: SyncPauseStore,
    private val events: SyncEvents,
    private val clock: () -> Long,
    private val tokens: TokenProvider,
    private val graph: GraphClient,
    private val graphStates: GraphStateStore,
    private val bell: BellState,
) : MailSyncer {
    private val state = MutableStateFlow<Map<String, FetchOutcome>>(emptyMap())

    /** Of this process only. */
    val outcomes: StateFlow<Map<String, FetchOutcome>> = state.asStateFlow()

    fun report(accountId: String, outcome: FetchOutcome?) = state.update {
        if (outcome == null) it - accountId else it + (accountId to outcome)
    }

    override suspend fun sync(accountId: String): SyncResult {
        val server = accounts.find(accountId)?.server ?: return SyncResult.Failed
        val loginVersion = pauses.loginVersion(accountId)
        if (server.kind == AccountKind.OUTLOOK) tryTheBellAgain(accountId)
        // Null if there is nothing to tell.
        var outcome: FetchOutcome? = FetchOutcome.Failed(ConnectionTrouble.SERVER)
        try {
            val trouble = Trouble()
            val result = when (server.kind) {
                AccountKind.POP3 -> pop3(accountId, trouble)
                AccountKind.OUTLOOK -> OutlookProbe(tokens, graph, graphStates, clock) { trouble.last = it }
                    .sync(accountId)
                else -> imap(accountId, trouble)
            }
            outcome = when (result) {
                null -> FetchOutcome.PasswordMissing
                is SyncResult.Ok -> FetchOutcome.Ok(result.newMails)
                is SyncResult.RetryLater -> FetchOutcome.Waiting
                SyncResult.NeedsLogin -> FetchOutcome.LoginRejected
                SyncResult.Failed -> FetchOutcome.Failed(trouble.last)
            }
            return result ?: SyncResult.NeedsLogin
        } catch (_: CredentialsUnavailableException) {
            outcome = FetchOutcome.PasswordUnavailable
            return SyncResult.Failed
        } catch (e: CancellationException) {
            outcome = if (e.isTimeLimit()) FetchOutcome.TimedOut else null
            throw e
        } finally {
            if (accounts.find(accountId)?.server?.sameMailboxAs(server) == true) {
                // Otherwise it is about the login the account had before.
                if (outcome != null && loginVersion == pauses.loginVersion(accountId)) {
                    report(accountId, outcome)
                }
            } else {
                // Changed or deleted meanwhile: the probe may have stored the old state again.
                withContext(NonCancellable) { logins.forgetState(accountId) }
            }
        }
    }

    /** After the bell gave up, a new day (or hour) may find IMAP switched on. */
    private suspend fun tryTheBellAgain(accountId: String) {
        if (!bell.retryDue(accountId, clock())) return
        accounts.setIdle(accountId, IdleSupport.UNKNOWN)
        events.record(AccountKind.OUTLOOK, SyncWord.BELL_RETRY)
    }

    private class Trouble(var last: ConnectionTrouble = ConnectionTrouble.SERVER)

    /** Null without a readable password, as for [pop3]. */
    private suspend fun imap(accountId: String, trouble: Trouble): SyncResult? {
        val config = logins.imap(accountId) ?: return null
        val client = object : ImapClient by imapClient {
            override suspend fun inboxState(config: ImapConfig): FolderState = try {
                imapClient.inboxState(config)
            } catch (e: ImapUnavailableException) {
                trouble.last = e.trouble
                throw e
            }
        }
        return ImapProbe(client, { config }, imapStates).sync(accountId)
    }

    private suspend fun pop3(accountId: String, trouble: Trouble): SyncResult? {
        val config = logins.pop3(accountId) ?: return null
        val client = object : Pop3Client {
            override suspend fun list(config: Pop3Config): Pop3Listing = try {
                pop3Client.list(config)
            } catch (e: Pop3UnavailableException) {
                trouble.last = e.trouble
                throw e
            }
        }
        return Pop3Probe(client, { config }, pop3States, accounts, events, clock).sync(accountId)
    }
}
