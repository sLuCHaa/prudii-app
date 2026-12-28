package com.prudii.mail.account

import com.prudii.mail.*
import com.prudii.mail.AccountMirrorGate
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.CredentialsUnavailableException
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.ScamStore
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.TroubleSink
import com.prudii.mail.mail.pop3.Pop3Files
import com.prudii.mail.sync.PendingOpRunner
import com.prudii.mail.sync.PendingResult
import com.prudii.mail.sync.SyncPauseStore
import com.prudii.mail.sync.SyncWord
import com.prudii.mail.sync.isTimeLimit
import com.prudii.mail.ui.SyncEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    data class Failed(val trouble: ConnectionTrouble, val cause: String? = null) : FetchOutcome
}

/** How many fetches of an account are on and have ended, and the new mails of all of them. */
data class FetchCount(val active: Int = 0, val ended: Int = 0, val arrived: Int = 0, val last: SyncEnd = SyncEnd.NOTHING) {
    internal fun after(outcome: FetchOutcome?) = FetchCount(
        active - 1, ended + 1, arrived + ((outcome as? FetchOutcome.Ok)?.newMails ?: 0),
        when (outcome) {
            is FetchOutcome.Ok -> SyncEnd.OK
            null, FetchOutcome.Waiting -> SyncEnd.NOTHING
            else -> SyncEnd.TROUBLE
        },
    )
}

/** The longest a flush may wait for its turn and run. */
private const val FLUSH_LIMIT_MILLIS = 90_000L

/** Picks the probe for the kind of account and remembers what to tell the user. */
class AccountSyncer(
    private val accounts: MailAccountStore,
    private val logins: AccountLogins,
    private val pauses: SyncPauseStore,
    private val events: SyncEvents,
    private val clock: () -> Long,
    private val bell: BellState,
    private val db: AppDatabase,
    private val locks: AccountLocks,
    private val gate: AccountMirrorGate,
    /** The syncer for a kind of account. */
    private val syncers: (AccountKind) -> MailboxSyncer?,
    /** Told after a run of an IMAP account whose first fetch is not finished. True if it goes on at once. */
    private val firstFetchOpen: (accountId: String, gotFurther: Boolean) -> Boolean,
    /** Sends the waiting actions of an IMAP login. */
    private val remoteActions: (ImapConfig) -> RemoteActions,
    /** The actions of an Outlook account (over Graph). */
    private val graphActions: RemoteActions,
    /** The actions of a POP3 account: they only change the device. */
    private val pop3Actions: RemoteActions,
    /** The source files of the POP3 accounts; swept after every fetch. */
    private val pop3Files: Pop3Files,
    /** Checks the new inbox mails for scam after a fetch. */
    private val scam: ScamStore? = null,
    /** Shows the new mails; null in tests without notifications. */
    private val notifier: MailNotifier? = null,
    /** True if new mails of this account may be shown now: switched on, app not open, permission given. */
    private val mayNotify: (accountId: String) -> Boolean = { false },
    /** Told which accounts are in their first fetch; null in tests that do not care. */
    private val firstFetches: FirstFetchTracker? = null,
) : MailSyncer {
    private val state = MutableStateFlow<Map<String, FetchOutcome>>(emptyMap())
    private val marks = MailStore(db)

    /** Of this process only. */
    val outcomes: StateFlow<Map<String, FetchOutcome>> = state.asStateFlow()

    fun report(accountId: String, outcome: FetchOutcome?) = state.update {
        if (outcome == null) it - accountId else it + (accountId to outcome)
    }

    private val counts = MutableStateFlow<Map<String, FetchCount>>(emptyMap())

    /** Every fetch of this process, whoever started it. */
    val runs: StateFlow<Map<String, FetchCount>> = counts.asStateFlow()

    private fun count(accountId: String, change: (FetchCount) -> FetchCount) =
        counts.update { it + (accountId to change(it[accountId] ?: FetchCount())) }

    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult {
        val server = accounts.find(accountId)?.server ?: return SyncResult.Failed
        var told: FetchOutcome? = null
        firstFetches?.let { tracker -> tellTracker { tracker.consider(accountId) } }
        count(accountId) { it.copy(active = it.active + 1) }
        try {
            return fetch(accountId, server, scope) { told = it }
        } finally {
            count(accountId) { it.after(told) }
        }
    }

    /** [tell] gets the outcome unless there is none, or it is about another login. */
    private suspend fun fetch(accountId: String, server: ServerSettings, scope: FetchScope, tell: (FetchOutcome) -> Unit): SyncResult {
        val loginVersion = pauses.loginVersion(accountId)
        if (server.kind == AccountKind.OUTLOOK) tryTheBellAgain(accountId)
        // Null if there is nothing to tell.
        var outcome: FetchOutcome? = FetchOutcome.Failed(ConnectionTrouble.SERVER)
        val before = progress(accountId)
        var timeLimit = false
        var ok = false
        var stuck = false
        try {
            // The runner's sink if there is one, so that the fetch log gets the cause too.
            val trouble = currentCoroutineContext()[TroubleSink] ?: TroubleSink()
            val result = when (server.kind) {
                AccountKind.POP3 -> pop3(accountId, scope, trouble)
                AccountKind.OUTLOOK -> outlook(accountId, scope, trouble)
                else -> imap(accountId, server.kind, scope, trouble)
            }
            outcome = when (result) {
                null -> FetchOutcome.PasswordMissing
                is SyncResult.Ok -> FetchOutcome.Ok(result.newMails)
                is SyncResult.RetryLater -> FetchOutcome.Waiting
                SyncResult.NeedsLogin -> FetchOutcome.LoginRejected
                SyncResult.Failed -> FetchOutcome.Failed(trouble.last, trouble.cause)
            }
            ok = result is SyncResult.Ok
            if (result is SyncResult.Ok) checkScam(accountId, server.kind)
            return result ?: SyncResult.NeedsLogin
        } catch (_: CredentialsUnavailableException) {
            outcome = FetchOutcome.PasswordUnavailable
            return SyncResult.Failed
        } catch (e: CancellationException) {
            timeLimit = e.isTimeLimit()
            outcome = if (timeLimit) FetchOutcome.TimedOut else null
            throw e
        } finally {
            // After every fetch, also a failed or cancelled one: what it stored before is announced once.
            withContext(NonCancellable) { announceNew(accountId) }
            if (accounts.find(accountId)?.server?.sameMailboxAs(server) == true) {
                // Otherwise it is about the login the account had before.
                if (outcome != null && loginVersion == pauses.loginVersion(accountId)) {
                    val next = if (timeLimit || ok) withContext(NonCancellable) { continueFirstFetch(accountId, before, timeLimit) } else null
                    val goesOn = next?.goesOn == true
                    stuck = ok && next?.stuck == true
                    // The time was up for this part only.
                    val end = if (goesOn && timeLimit) null else outcome
                    report(accountId, end)
                    end?.let(tell)
                }
            } else {
                // Changed or deleted meanwhile: the probe may have stored the old state again.
                withContext(NonCancellable) { logins.forgetState(accountId) }
            }
            firstFetches?.let { tracker -> withContext(NonCancellable) { tellTracker { tracker.ended(accountId, stuck) } } }
        }
    }

    /** Never throws: the card must not make a fetch look bad. */
    private suspend fun tellTracker(tell: suspend () -> Unit) {
        try {
            tell()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Without it the card shows less.
        }
    }

    /**
     * Shows the marked mails (unless it is not wanted), clears the marks, then takes down the notes of mails that
     * were read, moved or removed. A stop between show and clearing shows the same notes again, never new ones.
     * Never throws.
     */
    private suspend fun announceNew(accountId: String) {
        try {
            val ids = marks.unannounced(accountId)
            val account = accounts.find(accountId)
            val shouldShow = ids.isNotEmpty() && account != null && notifier != null && mayNotify(accountId)
            if (shouldShow) {
                val dao = db.mailDao()
                val folders = db.folderDao().folders(accountId)
                val canArchive = folders.any { it.role == com.prudii.mail.data.db.FolderRole.ARCHIVE } ||
                    (account!!.server.kind == AccountKind.GMAIL && folders.any { it.role == com.prudii.mail.data.db.FolderRole.ALL })
                val notes = ids.chunked(900).flatMap { dao.byIds(it) }
                    .sortedWith(compareByDescending<com.prudii.mail.data.db.MailEntity> { it.receivedAt }.thenByDescending { it.id })
                    .map { NewMailNote(it.id, it.fromName, it.fromAddress, it.subject, it.preview, it.receivedAt, canArchive) }
                notifier!!.show(accountId, account!!.title, account.color ?: 0, notes)
            }
            marks.announced(ids)
            val shown = notifier?.shown()?.get(accountId).orEmpty()
            if (shown.isNotEmpty()) {
                val unread = shown.chunked(900).flatMap { db.mailDao().unreadInboxAmong(it) }.toSet()
                notifier!!.cancel(shown - unread)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failing notification must not make a fetch look bad.
        }
    }

    /** Never throws: a failing check must not make a good fetch look bad. */
    private suspend fun checkScam(accountId: String, kind: AccountKind) {
        val store = scam ?: return
        try {
            store.checkPending(accountId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            events.record(kind, SyncWord.SCAM_FAILED)
        }
    }

    /** After the bell gave up, a new day (or hour) may find IMAP switched on. */
    private suspend fun tryTheBellAgain(accountId: String) {
        if (!bell.retryDue(accountId, clock())) return
        accounts.setIdle(accountId, IdleSupport.UNKNOWN)
        events.record(AccountKind.OUTLOOK, SyncWord.BELL_RETRY)
    }

    /** Null without a readable password, as for [pop3]. Sends the waiting actions before it fetches. */
    private suspend fun imap(accountId: String, kind: AccountKind, scope: FetchScope, trouble: TroubleSink): SyncResult? =
        locks.withAccount(accountId) {
            val config = logins.imap(accountId) ?: return@withAccount null
            val syncer = syncers(kind) ?: return@withAccount SyncResult.Failed
            gate.ensure(accountId)
            val sent = sendActions(accountId, kind, remoteActions(config))
            if (sent.needsLogin) return@withAccount SyncResult.NeedsLogin
            // The server asked for a break: no fetch now either.
            sent.notBefore?.let { return@withAccount SyncResult.RetryLater(it) }
            withContext(trouble) { syncer.sync(accountId, scope) }
        }

    /** A break the server asked for lands in the pause store, so that nothing is sent or fetched before its end. */
    private suspend fun sendActions(accountId: String, kind: AccountKind, remote: RemoteActions): PendingResult {
        val kinds = if (kind == AccountKind.IMAP || kind == AccountKind.GMAIL) {
            setOf(AccountKind.IMAP, AccountKind.GMAIL)
        } else {
            setOf(kind)
        }
        val loginVersion = pauses.loginVersion(accountId)
        val result = PendingOpRunner(db, { if (it in kinds) remote else null }, events, clock).run(accountId)
        result.notBefore?.let { pauses.hold(accountId, it, clock(), loginVersion) }
        return result
    }

    /** Sends the waiting actions of an account now, unless a fetch is on; waits its turn. */
    suspend fun flush(accountId: String) {
        val server = accounts.find(accountId)?.server ?: return
        if (server.kind == AccountKind.POP3) {
            // Local only: no login, no hold.
            withTimeoutOrNull(FLUSH_LIMIT_MILLIS) {
                locks.withAccount(accountId) { sendActions(accountId, AccountKind.POP3, pop3Actions) }
            }
            return
        }
        if (pauses.needsLogin(accountId)) return
        if (pauses.isOnHold(accountId, clock())) return
        val loginVersion = pauses.loginVersion(accountId)
        val result = withTimeoutOrNull(FLUSH_LIMIT_MILLIS) {
            locks.withAccount(accountId) {
                if (server.kind == AccountKind.OUTLOOK) {
                    sendActions(accountId, AccountKind.OUTLOOK, graphActions)
                } else {
                    val config = logins.imap(accountId) ?: return@withAccount null
                    sendActions(accountId, server.kind, remoteActions(config))
                }
            }
        }
        if (result?.needsLogin == true && pauses.loginRejected(accountId, loginVersion)) {
            report(accountId, FetchOutcome.LoginRejected)
        }
    }

    /** What the cursors of the folders say; changes when a run got further. */
    private suspend fun progress(accountId: String): List<Any> =
        db.folderDao().folders(accountId).map { FolderProgress(it.id, it.syncedUpTo, it.backfillTo, it.syncLink) } +
            // POP3 moves no cursor while it loads mail after mail: the stored mails count as progress too.
            db.accountDao().mailCount(accountId)

    /** The link is a cursor too: a run that only moved it did get further. */
    private data class FolderProgress(val id: Long, val syncedUpTo: Long?, val backfillTo: Long?, val syncLink: String?) {
        override fun toString() = "FolderProgress(redacted)"
    }

    /** [stuck]: folders are open, but the run got no further and had its time. */
    private class Continuing(val goesOn: Boolean, val stuck: Boolean = false)

    private suspend fun continueFirstFetch(
        accountId: String,
        before: List<Any>,
        timeLimit: Boolean,
    ): Continuing {
        val server = accounts.find(accountId)?.server ?: return Continuing(false)
        val folders = db.folderDao().folders(accountId)
        val relevant = folders.filter { it.selectable && countsForFirstFetch(server.kind, it.role) }
        val unfinished = if (relevant.isEmpty()) timeLimit else relevant.any { it.syncedUpTo == null || it.backfillTo != 0L }
        if (!unfinished) return Continuing(false)
        val gotFurther = progress(accountId) != before
        // A run that ended in time without getting any further would only repeat itself.
        if (!timeLimit && !gotFurther) return Continuing(false, stuck = true)
        return Continuing(firstFetchOpen(accountId, gotFurther))
    }

    /** Sends the waiting actions first (they only change the device, so a hold does not stop them), then fetches. */
    private suspend fun pop3(accountId: String, scope: FetchScope, trouble: TroubleSink): SyncResult? =
        locks.withAccount(accountId) {
            val syncer = syncers(AccountKind.POP3) ?: return@withAccount SyncResult.Failed
            gate.ensure(accountId)
            sendActions(accountId, AccountKind.POP3, pop3Actions)
            logins.pop3(accountId) ?: return@withAccount null
            val result = withContext(trouble) { syncer.sync(accountId, scope) }
            sweep(accountId)
            result
        }

    private suspend fun outlook(accountId: String, scope: FetchScope, trouble: TroubleSink): SyncResult? =
        locks.withAccount(accountId) {
            val syncer = syncers(AccountKind.OUTLOOK) ?: return@withAccount SyncResult.Failed
            gate.ensure(accountId)
            val sent = sendActions(accountId, AccountKind.OUTLOOK, graphActions)
            if (sent.needsLogin) return@withAccount SyncResult.NeedsLogin
            sent.notBefore?.let { return@withAccount SyncResult.RetryLater(it) }
            withContext(trouble) { syncer.sync(accountId, scope) }
        }

    /** Removes source files of mails that are gone. */
    private suspend fun sweep(accountId: String) {
        val known = db.pop3MailDao().forAccount(accountId).mapNotNull { it.source }.toSet()
        pop3Files.sweep(accountId, known, clock())
    }
}
