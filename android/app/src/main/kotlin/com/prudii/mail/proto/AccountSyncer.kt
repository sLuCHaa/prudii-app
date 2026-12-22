package com.prudii.mail.proto

import com.prudii.mail.AccountMirrorGate
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.sync.PendingOpRunner
import com.prudii.mail.sync.PendingResult
import kotlinx.coroutines.withTimeoutOrNull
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
import com.prudii.mail.mail.imap.ImapActions
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapSyncer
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

/** The longest a flush may wait for its turn and run. */
private const val FLUSH_LIMIT_MILLIS = 90_000L

/** Picks the probe for the kind of account and remembers what to tell the user. */
class AccountSyncer(
    private val accounts: ProtoAccountStore,
    private val logins: AccountLogins,
    private val imapClient: ImapClient,
    private val pop3Client: Pop3Client,
    private val pop3States: Pop3StateStore,
    private val pauses: SyncPauseStore,
    private val events: SyncEvents,
    private val clock: () -> Long,
    private val tokens: TokenProvider,
    private val graph: GraphClient,
    private val graphStates: GraphStateStore,
    private val bell: BellState,
    private val db: AppDatabase,
    private val store: MailStore,
    private val locks: AccountLocks,
    private val gate: AccountMirrorGate,
    /** Told after a run of an IMAP account whose first fetch is not finished. True if it goes on at once. */
    private val firstFetchOpen: (accountId: String, gotFurther: Boolean) -> Boolean,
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
        val before = if (server.isImap()) progress(accountId) else null
        var timeLimit = false
        var ok = false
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
            ok = result is SyncResult.Ok
            return result ?: SyncResult.NeedsLogin
        } catch (_: CredentialsUnavailableException) {
            outcome = FetchOutcome.PasswordUnavailable
            return SyncResult.Failed
        } catch (e: CancellationException) {
            timeLimit = e.isTimeLimit()
            outcome = if (timeLimit) FetchOutcome.TimedOut else null
            throw e
        } finally {
            if (accounts.find(accountId)?.server?.sameMailboxAs(server) == true) {
                // Otherwise it is about the login the account had before.
                if (outcome != null && loginVersion == pauses.loginVersion(accountId)) {
                    val goesOn = before != null && (timeLimit || ok) &&
                        withContext(NonCancellable) { continueFirstFetch(accountId, before, timeLimit) }
                    // The time was up for this part only.
                    report(accountId, if (goesOn && timeLimit) null else outcome)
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

    private fun ServerSettings.isImap() = kind == AccountKind.IMAP || kind == AccountKind.GMAIL

    /** Null without a readable password, as for [pop3]. Sends the waiting actions before it fetches. */
    private suspend fun imap(accountId: String, trouble: Trouble): SyncResult? = locks.withAccount(accountId) {
        val config = logins.imap(accountId) ?: return@withAccount null
        gate.ensure(accountId)
        if (sendActions(accountId, config).needsLogin) return@withAccount SyncResult.NeedsLogin
        ImapSyncer(imapClient, { config }, store, db, clock) { trouble.last = it }.sync(accountId)
    }

    private suspend fun sendActions(accountId: String, config: com.prudii.mail.mail.imap.ImapConfig): PendingResult {
        val remote = ImapActions(imapClient) { config }
        val kinds = setOf(AccountKind.IMAP, AccountKind.GMAIL)
        return PendingOpRunner(db, { if (it in kinds) remote else null }, events, clock).run(accountId)
    }

    /** Sends the waiting actions of an account now, unless a fetch is on; waits its turn. */
    suspend fun flush(accountId: String) {
        val server = accounts.find(accountId)?.server ?: return
        if (!server.isImap() || pauses.needsLogin(accountId)) return
        val loginVersion = pauses.loginVersion(accountId)
        val result = withTimeoutOrNull(FLUSH_LIMIT_MILLIS) {
            locks.withAccount(accountId) {
                val config = logins.imap(accountId) ?: return@withAccount null
                sendActions(accountId, config)
            }
        }
        if (result?.needsLogin == true && pauses.loginRejected(accountId, loginVersion)) {
            report(accountId, FetchOutcome.LoginRejected)
        }
    }

    /** What the cursors of the folders say; changes when a run got further. */
    private suspend fun progress(accountId: String): List<Triple<Long, Long?, Long?>> =
        db.folderDao().folders(accountId).map { Triple(it.id, it.syncedUpTo, it.backfillTo) }

    private suspend fun continueFirstFetch(
        accountId: String,
        before: List<Triple<Long, Long?, Long?>>,
        timeLimit: Boolean,
    ): Boolean {
        val server = accounts.find(accountId)?.server ?: return false
        val folders = db.folderDao().folders(accountId)
        val gmail = server.kind == AccountKind.GMAIL
        val relevant = folders.filter {
            it.selectable && !(gmail && it.role in setOf(FolderRole.ALL, FolderRole.STARRED, FolderRole.IMPORTANT))
        }
        val unfinished = if (relevant.isEmpty()) timeLimit else relevant.any { it.syncedUpTo == null || it.backfillTo != 0L }
        if (!unfinished) return false
        val gotFurther = progress(accountId) != before
        // A run that ended in time without getting any further would only repeat itself.
        if (!timeLimit && !gotFurther) return false
        return firstFetchOpen(accountId, gotFurther)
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
