package com.prudii.mail.mail.imap

import android.database.sqlite.SQLiteException
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.forFetch
import com.prudii.mail.mail.net.reportTrouble
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException

private const val CHUNK = 100
private const val OLDER = 200
private const val WINDOW_DAYS = 90L
private const val FLAGS_EVERY_MILLIS = 6 * 60 * 60 * 1000L

/** With CONDSTORE, all marks of a folder are still compared in full once in this time, as a safety net. */
private const val FULL_COMPARE_MILLIS = 24 * 60 * 60 * 1000L

/** Gmail folders that only hold copies of mails; they are loaded when the user opens them. */
private val GMAIL_COPIES = setOf(FolderRole.ALL, FolderRole.STARRED, FolderRole.IMPORTANT)

/**
 * Fetches mails over IMAP into the database. Never holds a lock itself: the caller wraps
 * a call in `AccountLocks.withAccount`. Errors carry no server text and no mail data.
 */
class ImapSyncer(
    private val client: ImapClient,
    private val configs: ImapConfigLookup,
    private val store: MailStore,
    private val db: AppDatabase,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit,
    private val onStep: (FolderStep) -> Unit = {},
) : MailboxSyncer {
    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult =
        guarded(accountId, { SyncResult.NeedsLogin }, SyncResult.Failed) { syncAccount(accountId, scope) }

    /** A folder the user has just opened. */
    override suspend fun syncFolder(accountId: String, folderId: Long): SyncResult =
        guarded(accountId, { SyncResult.NeedsLogin }, SyncResult.Failed) {
            val folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable }
                ?: return@guarded SyncResult.Ok(0)
            // The marks stay: only a normal run reports the count, so that an aborted run's news is not lost here.
            syncFolder(folder)
            SyncResult.Ok(0)
        }

    /**
     * 200 more, below the oldest one; from the top if the window was empty. Mails that have arrived since
     * the last sync are left to the next one, which counts them as new.
     */
    override suspend fun loadOlder(accountId: String, folderId: Long): OlderResult =
        guarded(accountId, { OlderResult.NEEDS_LOGIN }, OlderResult.FAILED) {
            val folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable }
            val syncedUpTo = folder?.syncedUpTo ?: return@guarded OlderResult.FAILED
            val state = open(folder.path, writable = false)
            if (folder.uidValidity != state.uidValidity) return@guarded OlderResult.FAILED // the next sync reloads it
            val below = store.lowestUid(folderId) ?: (syncedUpTo + 1)
            val uids = uidsBelow(below).sortedDescending().take(OLDER)
            for (chunk in uids.chunked(CHUNK)) {
                val mails = mails(chunk)
                val current = db.folderDao().folder(folderId) ?: return@guarded OlderResult.FAILED
                val reached = current.backfillTo?.takeIf { it > 0 }?.let { minOf(it, chunk.last()) } ?: current.backfillTo
                store.putPage(current.copy(backfillTo = reached), mails)
            }
            if (uids.isEmpty()) OlderResult.NONE_LEFT else OlderResult.LOADED
        }

    private suspend fun <T> guarded(
        accountId: String,
        onLogin: (ImapLoginException) -> T,
        onFailed: T,
        work: suspend ImapMailbox.() -> T,
    ): T {
        try {
            val config = configs.config(accountId) ?: return onFailed
            return client.mailbox(config, work)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImapLoginException) {
            return onLogin(e)
        } catch (e: ImapUnavailableException) {
            reportTrouble(e.trouble.forFetch())
            onTrouble(e.trouble.forFetch())
            return onFailed
        } catch (e: ImapException) {
            return onFailed
        } catch (e: SQLiteException) {
            // A full disk or a broken file: the cursors stand where the last page left them.
            return onFailed
        }
    }

    private suspend fun ImapMailbox.syncAccount(accountId: String, scope: FetchScope): SyncResult {
        val folders = store.putFolders(accountId, folders())
        // The inbox always goes first; the sort is stable.
        for (folder in folders.filter { it.selectable }.sortedBy { if (it.role == FolderRole.INBOX) 0 else 1 }) {
            if (isGmail && folder.role in GMAIL_COPIES) continue
            if (scope == FetchScope.CORE && folder.role != FolderRole.INBOX && folder.role != FolderRole.SPAM &&
                folder.syncedUpTo != null && folder.backfillTo == 0L
            ) continue
            if (folder.role != FolderRole.INBOX && !isDue(folder)) continue
            syncFolder(folder)
        }
        // The marks stay on the rows until the caller has announced them: a run that breaks off leaves them for the next one.
        return SyncResult.Ok(store.unannounced(accountId).size)
    }

    private suspend fun ImapMailbox.isDue(folder: FolderEntity): Boolean {
        val checked = folder.flagsCheckedAt
        if (folder.syncedUpTo == null || folder.backfillTo != 0L || checked == null || clock() - checked > FLAGS_EVERY_MILLIS) return true
        val state = status(folder.path)
        return state.uidValidity != folder.uidValidity || state.uidNext != folder.serverUidNext || state.messages != folder.serverMessages
    }

    private fun windowStart(): LocalDate = Instant.ofEpochMilli(clock()).atZone(ZoneOffset.UTC).toLocalDate().minusDays(WINDOW_DAYS)

    /** New unread mails of an inbox are marked by the write that stores them. */
    private suspend fun ImapMailbox.syncFolder(start: FolderEntity) {
        val state = open(start.path, writable = false)
        var folder = start
        val firstFetch = start.syncedUpTo == null || start.backfillTo != 0L
        if (firstFetch) onStep(FolderStep(start.accountId, start.id))
        if (folder.uidValidity != null && folder.uidValidity != state.uidValidity) {
            store.startReload(folder.id, state.uidValidity)
            folder = db.folderDao().folder(folder.id) ?: return
        }
        // CONDSTORE: only when both the old and the new number exist and nothing says the whole folder must be compared.
        val now = clock()
        val oldModSeq = folder.highestModSeq
        val newModSeq = state.highestModSeq
        val delta = !firstFetch && folder.syncedUpTo != null && oldModSeq != null && newModSeq != null && newModSeq >= oldModSeq &&
            folder.serverUidNext != null && folder.serverMessages != null &&
            folder.flagsFullAt.let { it != null && it <= now && now - it <= FULL_COMPARE_MILLIS }
        var arrived = 0
        var syncedUpTo = folder.syncedUpTo
        if (syncedUpTo == null) {
            // First time, or after a reload: what arrives from now on is new, everything below is the window.
            syncedUpTo = state.uidNext - 1
            folder = save(folder.copy(uidValidity = state.uidValidity, syncedUpTo = syncedUpTo, backfillTo = state.uidNext), emptyList())
        } else {
            // One search for both: what to load (above what is loaded) and what has arrived since the last run (above the old UIDNEXT).
            val oldNext = folder.serverUidNext
            val found = uidsAbove(if (delta && oldNext != null) minOf(syncedUpTo, oldNext - 1) else syncedUpTo).sorted()
            if (delta && oldNext != null) arrived = found.count { it >= oldNext }
            for (chunk in found.filter { it > syncedUpTo }.chunked(CHUNK)) {
                val mails = mails(chunk)
                folder = folder.copy(syncedUpTo = chunk.last())
                store.putPage(folder, mails, announce = folder.role == FolderRole.INBOX)
            }
            syncedUpTo = folder.syncedUpTo!!
        }

        // Flags and deletions in the loaded range. A failed command throws before anything is touched.
        val lowest = listOfNotNull(folder.backfillTo?.takeIf { it > 0 }, store.lowestUid(folder.id)).minOrNull()
        var checkedAt = folder.flagsCheckedAt
        var fullAt: Long? = folder.flagsFullAt
        if (delta) {
            if (lowest != null && lowest <= syncedUpTo) {
                // A changed number: ask for the changed marks only. The same number: nothing to ask for.
                if (newModSeq != oldModSeq) store.applyFlags(folder.id, changedFlags(lowest, syncedUpTo, oldModSeq))
                // A removed mail does not change the number, so it is counted: what was there, plus what came, minus what is there.
                if (folder.serverMessages!! + arrived - state.messages != 0) {
                    store.removeMissing(folder.id, lowest, syncedUpTo, uidsBetween(lowest, syncedUpTo))
                }
                checkedAt = clock()
            }
        } else {
            if (lowest != null && lowest <= syncedUpTo) {
                store.reconcile(folder.id, lowest, syncedUpTo, flags(lowest, syncedUpTo))
                checkedAt = clock()
            }
            fullAt = if (newModSeq != null) clock() else null
        }

        if (folder.backfillTo != 0L) {
            val below = folder.backfillTo ?: (state.uidNext)
            // The whole window, without what has arrived since the open: it is the count the user sees.
            val window = uidsSince(windowStart()).filter { it <= syncedUpTo }
            val step = { loaded: Int -> if (firstFetch) onStep(FolderStep(folder.accountId, folder.id, loaded, window.size)) }
            step(window.count { it >= below })
            for (chunk in window.filter { it < below }.sortedDescending().chunked(CHUNK)) {
                val mails = mails(chunk)
                folder = save(folder.copy(backfillTo = chunk.last()), mails)
                step(window.count { it >= chunk.last() })
            }
            folder = save(folder.copy(backfillTo = 0), emptyList())
        }

        if (folder.backfillTo == 0L && store.hasDetached(folder.id)) {
            settleReloaded(folder)
            store.finishReload(folder.id)
        }
        save(
            // The number of the open, only now: a run that breaks off leaves the old one, and a change during the run is fetched again.
            folder.copy(
                serverUidNext = state.uidNext, serverMessages = state.messages, flagsCheckedAt = checkedAt ?: clock(), syncedAt = clock(),
                highestModSeq = newModSeq, flagsFullAt = if (newModSeq != null) fullAt else null,
            ),
            emptyList(),
        )
    }

    private suspend fun save(folder: FolderEntity, mails: List<NewMail>): FolderEntity {
        store.putPage(folder, mails)
        return folder
    }

    /**
     * After a reload, mails with waiting actions that lie outside the window are looked up by
     * Message-ID. Only one exact hit is a match; two hits are not clear, so the actions fail.
     */
    private suspend fun ImapMailbox.settleReloaded(folder: FolderEntity) {
        for (row in store.detachedWithWaitingOps(folder.id)) {
            val messageId = row.messageId ?: continue
            val hits = mails(uidsByMessageId(messageId)).filter { it.messageId == messageId }
            when (hits.size) {
                0 -> Unit
                1 -> store.putPage(folder, hits)
                else -> store.failOps(row.id)
            }
        }
    }
}
