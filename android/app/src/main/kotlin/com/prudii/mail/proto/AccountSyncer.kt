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
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.GraphClient
import com.prudii.mail.mail.graph.GraphStateStore
import com.prudii.mail.mail.graph.OutlookProbe
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.TroubleSink
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Outcome
import com.prudii.mail.mail.pop3.Pop3Probe
import com.prudii.mail.mail.pop3.Pop3Session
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
    /** The syncer for a kind of account. Outlook and POP3 have none yet and use their probes. */
    private val syncers: (AccountKind) -> MailboxSyncer?,
    /** Told after a run of an IMAP account whose first fetch is not finished. True if it goes on at once. */
    private val firstFetchOpen: (accountId: String, gotFurther: Boolean) -> Boolean,
    /** Sends the waiting actions of an IMAP login. */
    private val remoteActions: (ImapConfig) -> RemoteActions,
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
            val trouble = TroubleSink()
            val result = when (server.kind) {
                AccountKind.POP3 -> pop3(accountId, trouble)
                AccountKind.OUTLOOK -> OutlookProbe(tokens, graph, graphStates, clock) { trouble.last = it }
                    .sync(accountId)
                else -> imap(accountId, server.kind, trouble)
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

    private fun ServerSettings.isImap() = kind == AccountKind.IMAP || kind == AccountKind.GMAIL

    /** Null without a readable password, as for [pop3]. Sends the waiting actions before it fetches. */
    private suspend fun imap(accountId: String, kind: AccountKind, trouble: TroubleSink): SyncResult? =
        locks.withAccount(accountId) {
            val config = logins.imap(accountId) ?: return@withAccount null
            val syncer = syncers(kind) ?: return@withAccount SyncResult.Failed
            gate.ensure(accountId)
            val sent = sendActions(accountId, config)
            if (sent.needsLogin) return@withAccount SyncResult.NeedsLogin
            // The server asked for a break: no fetch now either.
            sent.notBefore?.let { return@withAccount SyncResult.RetryLater(it) }
            withContext(trouble) { syncer.sync(accountId) }
        }

    /** A break the server asked for lands in the pause store, so that nothing is sent or fetched before its end. */
    private suspend fun sendActions(accountId: String, config: ImapConfig): PendingResult {
        val remote = remoteActions(config)
        val kinds = setOf(AccountKind.IMAP, AccountKind.GMAIL)
        val loginVersion = pauses.loginVersion(accountId)
        val result = PendingOpRunner(db, { if (it in kinds) remote else null }, events, clock).run(accountId)
        result.notBefore?.let { pauses.hold(accountId, it, clock(), loginVersion) }
        return result
    }

    /** Sends the waiting actions of an account now, unless a fetch is on; waits its turn. */
    suspend fun flush(accountId: String) {
        val server = accounts.find(accountId)?.server ?: return
        if (!server.isImap() || pauses.needsLogin(accountId)) return
        if (pauses.isOnHold(accountId, clock())) return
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
    private suspend fun progress(accountId: String): List<FolderProgress> =
        db.folderDao().folders(accountId).map { FolderProgress(it.id, it.syncedUpTo, it.backfillTo, it.syncLink) }

    /** The link is a cursor too: a run that only moved it did get further. */
    private data class FolderProgress(val id: Long, val syncedUpTo: Long?, val backfillTo: Long?, val syncLink: String?) {
        override fun toString() = "FolderProgress(redacted)"
    }

    private suspend fun continueFirstFetch(
        accountId: String,
        before: List<FolderProgress>,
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

    private suspend fun pop3(accountId: String, trouble: TroubleSink): SyncResult? {
        val config = logins.pop3(accountId) ?: return null
        val client = TroublePop3Client(pop3Client, trouble)
        return Pop3Probe(client, { config }, pop3States, accounts, events, clock).sync(accountId)
    }
}

/** Passes calls on and remembers why a connection failed. */
internal class TroublePop3Client(private val inner: Pop3Client, private val trouble: TroubleSink) : Pop3Client {
    override suspend fun list(config: Pop3Config): Pop3Listing = try {
        inner.list(config)
    } catch (e: Pop3UnavailableException) {
        trouble.last = e.trouble
        throw e
    }

    override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> = try {
        inner.session(config, work)
    } catch (e: Pop3UnavailableException) {
        trouble.last = e.trouble
        throw e
    }
}
