package com.prudii.mail.mail.imap

import android.database.sqlite.SQLiteException
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.net.ConnectionTrouble
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException

private const val CHUNK = 100
private const val OLDER = 200
private const val WINDOW_DAYS = 90L
private const val FLAGS_EVERY_MILLIS = 6 * 60 * 60 * 1000L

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
) : MailSyncer {
    override suspend fun sync(accountId: String): SyncResult =
        guarded(accountId, SyncResult.NeedsLogin, SyncResult.Failed) { syncAccount(accountId) }

    /** A folder the user has just opened. */
    suspend fun syncFolder(accountId: String, folderId: Long): SyncResult =
        guarded(accountId, SyncResult.NeedsLogin, SyncResult.Failed) {
            val folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable }
                ?: return@guarded SyncResult.Ok(0)
            SyncResult.Ok(syncFolder(folder))
        }

    /**
     * 200 more, below the oldest one. False: there are no older ones, or they could not be
     * fetched now (the trouble is reported as for a sync).
     */
    suspend fun loadOlder(accountId: String, folderId: Long): Boolean =
        guarded(accountId, false, false) {
            var folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable && it.syncedUpTo != null }
                ?: return@guarded false
            val state = open(folder.path, writable = false)
            if (folder.uidValidity != state.uidValidity) return@guarded false // the next sync reloads it
            val lowest = store.lowestUid(folderId) ?: return@guarded false
            val uids = uidsBelow(lowest).sortedDescending().take(OLDER)
            for (chunk in uids.chunked(CHUNK)) {
                val mails = mails(chunk)
                val current = db.folderDao().folder(folderId) ?: return@guarded false
                val reached = current.backfillTo?.takeIf { it > 0 }?.let { minOf(it, chunk.last()) } ?: current.backfillTo
                folder = current.copy(backfillTo = reached)
                store.putPage(folder, mails)
            }
            uids.isNotEmpty()
        }

    private suspend fun <T> guarded(accountId: String, onLogin: T, onFailed: T, work: suspend ImapMailbox.() -> T): T {
        try {
            val config = configs.config(accountId) ?: return onFailed
            return client.mailbox(config, work)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImapLoginException) {
            return onLogin
        } catch (e: ImapUnavailableException) {
            onTrouble(e.trouble)
            return onFailed
        } catch (e: ImapException) {
            return onFailed
        } catch (e: SQLiteException) {
            // A full disk or a broken file: the cursors stand where the last page left them.
            return onFailed
        }
    }

    private suspend fun ImapMailbox.syncAccount(accountId: String): SyncResult {
        val folders = store.putFolders(accountId, folders())
        var fresh = 0
        // The inbox always goes first; the sort is stable.
        for (folder in folders.filter { it.selectable }.sortedBy { if (it.role == FolderRole.INBOX) 0 else 1 }) {
            if (isGmail && folder.role in GMAIL_COPIES) continue
            if (folder.role != FolderRole.INBOX && !isDue(folder)) continue
            fresh += syncFolder(folder)
        }
        return SyncResult.Ok(fresh)
    }

    private suspend fun ImapMailbox.isDue(folder: FolderEntity): Boolean {
        val checked = folder.flagsCheckedAt
        if (folder.syncedUpTo == null || folder.backfillTo != 0L || checked == null || clock() - checked > FLAGS_EVERY_MILLIS) return true
        val state = status(folder.path)
        return state.uidValidity != folder.uidValidity || state.uidNext != folder.serverUidNext || state.messages != folder.serverMessages
    }

    private fun windowStart(): LocalDate = Instant.ofEpochMilli(clock()).atZone(ZoneOffset.UTC).toLocalDate().minusDays(WINDOW_DAYS)

    /** Returns the number of new unread mails in the inbox. */
    private suspend fun ImapMailbox.syncFolder(start: FolderEntity): Int {
        val state = open(start.path, writable = false)
        var folder = start
        var fresh = 0
        if (folder.uidValidity != null && folder.uidValidity != state.uidValidity) {
            store.startReload(folder.id, state.uidValidity)
            folder = db.folderDao().folder(folder.id) ?: return 0
        }
        var syncedUpTo = folder.syncedUpTo
        if (syncedUpTo == null) {
            // First time, or after a reload: what arrives from now on is new, everything below is the window.
            syncedUpTo = state.uidNext - 1
            folder = save(folder.copy(uidValidity = state.uidValidity, syncedUpTo = syncedUpTo, backfillTo = state.uidNext), emptyList())
        } else {
            for (chunk in uidsAbove(syncedUpTo).sorted().chunked(CHUNK)) {
                val mails = mails(chunk)
                folder = folder.copy(syncedUpTo = chunk.last())
                val created = store.putPage(folder, mails)
                if (folder.role == FolderRole.INBOX && created.isNotEmpty()) fresh += mails.count { !it.flags.read }
            }
            syncedUpTo = folder.syncedUpTo!!
        }

        // Flags and deletions in the loaded range. A failed command throws before anything is touched.
        val lowest = listOfNotNull(folder.backfillTo?.takeIf { it > 0 }, store.lowestUid(folder.id)).minOrNull()
        var checkedAt = folder.flagsCheckedAt
        if (lowest != null && lowest <= syncedUpTo) {
            store.reconcile(folder.id, lowest, syncedUpTo, flags(lowest, syncedUpTo))
            checkedAt = clock()
        }

        if (folder.backfillTo != 0L) {
            val below = folder.backfillTo ?: (state.uidNext)
            for (chunk in uidsSince(windowStart()).filter { it < below }.sortedDescending().chunked(CHUNK)) {
                val mails = mails(chunk)
                folder = save(folder.copy(backfillTo = chunk.last()), mails)
            }
            folder = save(folder.copy(backfillTo = 0), emptyList())
        }

        if (folder.backfillTo == 0L && store.hasDetached(folder.id)) {
            settleReloaded(folder)
            store.finishReload(folder.id)
        }
        save(
            folder.copy(serverUidNext = state.uidNext, serverMessages = state.messages, flagsCheckedAt = checkedAt ?: clock(), syncedAt = clock()),
            emptyList(),
        )
        return fresh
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
