package com.prudii.mail.account

import android.content.SharedPreferences
import androidx.core.content.edit
import com.prudii.mail.AppState
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FirstFetchFolder
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.inbox.CurrentFolder
import com.prudii.mail.inbox.FetchPhase
import com.prudii.mail.inbox.FirstFetch
import com.prudii.mail.isTrouble
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update

private const val DONE_KEY = "done"

/** At most two new values a second. */
private const val EVERY_MILLIS = 500L

/**
 * Knows which accounts are in their first fetch and how far each one is. What counts as a first fetch is the
 * account's own mark in [prefs]: cursors alone cannot tell it from a folder that is new on the server.
 */
class FirstFetchTracker(
    private val db: AppDatabase,
    private val prefs: SharedPreferences,
    private val kindOf: (accountId: String) -> AccountKind?,
) {
    /** The accounts of the card, also those that are done; it goes when the card does. */
    private val tracked = MutableStateFlow<Set<String>>(emptySet())
    private val steps = MutableStateFlow<Map<String, FolderStep>>(emptyMap())

    /** The account that ran last; it keeps its state in the gap between two parts. */
    @Volatile private var lastActive: String? = null
    private val phases = ConcurrentHashMap<String, FetchPhase>()

    private fun marked(accountId: String) = accountId in prefs.getStringSet(DONE_KEY, emptySet()).orEmpty()

    private fun mark(accountId: String) = synchronized(prefs) {
        val now = prefs.getStringSet(DONE_KEY, emptySet()).orEmpty()
        if (accountId !in now) prefs.edit { putStringSet(DONE_KEY, now + accountId) }
    }

    private fun unmark(accountId: String) = synchronized(prefs) {
        val now = prefs.getStringSet(DONE_KEY, emptySet()).orEmpty()
        if (accountId in now) prefs.edit { putStringSet(DONE_KEY, now - accountId) }
    }

    /** Does this account belong in the card? Calling it again changes nothing. */
    suspend fun consider(accountId: String) {
        val kind = kindOf(accountId) ?: return
        val folders = db.folderDao().folders(accountId)
        if (folders.none { it.role == FolderRole.INBOX && it.syncedAt != null }) {
            // A new account, or a new server.
            unmark(accountId)
            steps.update { it - accountId }
            phases.remove(accountId)
            // Only a new account sweeps away the finished ones; one that is in the card already does not.
            tracked.update { all -> if (accountId in all) all else all.filterNot { marked(it) }.toSet() + accountId }
            return
        }
        if (marked(accountId)) return
        val relevant = folders.filter { it.selectable && countsForFirstFetch(kind, it.role) }
        if (relevant.all { it.syncedUpTo != null && it.backfillTo == 0L }) {
            // Somebody who had the app before: no card.
            mark(accountId)
            return
        }
        tracked.update { it + accountId }
    }

    /** From the syncers, from any thread. */
    fun step(step: FolderStep) = steps.update { all ->
        val old = all[step.accountId]
        // A new part starts without numbers: the count must not fall back.
        val next = if (old != null && old.folderId == step.folderId && step.loaded == null) old else step
        all + (step.accountId to next)
    }

    /** [stuck]: the run was Ok, but did not get any further, though folders are open. */
    suspend fun ended(accountId: String, stuck: Boolean) {
        val kind = kindOf(accountId) ?: return
        if (accountId !in tracked.value) return
        if (stuck) return mark(accountId)
        val relevant = db.folderDao().folders(accountId).filter { it.selectable && countsForFirstFetch(kind, it.role) }
        if (relevant.isNotEmpty() && relevant.all { it.syncedUpTo != null && it.backfillTo == 0L }) mark(accountId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun states(app: Flow<AppState>): Flow<List<FirstFetch>> =
        tracked.flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyList()) else watch(ids, app)
        }
            .distinctUntilChanged()
            .conflate()
            .transform {
                emit(it)
                delay(EVERY_MILLIS)
            }

    private fun watch(ids: Set<String>, app: Flow<AppState>): Flow<List<FirstFetch>> {
        val mails = combine(ids.map { id -> db.accountDao().loadedMails(id) }) { counts -> ids.zip(counts.toList()).toMap() }
        return combine(app, db.folderDao().firstFetchFolders(ids), mails, steps) { state, folders, counts, stepOf ->
            val list = ArrayList<FirstFetch>()
            val anyActive = state.accounts.any { it.active }
            state.accounts.firstOrNull { it.active }?.let { lastActive = it.account.id }
            val last = lastActive
            for (account in state.accounts) {
                val id = account.account.id
                if (id !in ids || account.needsLogin || account.outcome == FetchOutcome.LoginRejected) continue
                val kind = account.account.server.kind
                val pop3 = kind == AccountKind.POP3
                val rows = folders.filter { it.accountId == id && countsForFirstFetch(kind, it.role) }
                if (!marked(id) && rows.isNotEmpty() && rows.all { it.done }) mark(id)
                val phase = when {
                    marked(id) -> FetchPhase.DONE
                    account.active -> if (rows.isEmpty()) FetchPhase.SEARCHING else FetchPhase.RUNNING
                    !anyActive && account.fetching && last == id && phases[id] == FetchPhase.RUNNING -> FetchPhase.RUNNING
                    !account.fetching && account.outcome.isTrouble -> FetchPhase.FAILED
                    else -> FetchPhase.WAITING
                }
                phases[id] = phase
                val done = rows.count { it.done }
                list += FirstFetch(
                    accountId = id,
                    phase = phase,
                    foldersDone = if (pop3) 0 else done,
                    folders = if (pop3) 0 else rows.size,
                    mails = counts[id] ?: 0,
                    folder = if (pop3 || phase == FetchPhase.DONE) null else currentFolder(rows, stepOf[id]),
                    pop3 = pop3,
                )
            }
            list
        }
    }

    private fun currentFolder(rows: List<FirstFetchFolder>, step: FolderStep?): CurrentFolder? {
        val row = rows.firstOrNull { it.id == step?.folderId }?.takeUnless { it.done } ?: return null
        return CurrentFolder(row.name, row.role, step?.loaded, step?.total)
    }
}
