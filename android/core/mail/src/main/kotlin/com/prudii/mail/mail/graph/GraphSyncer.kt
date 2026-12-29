package com.prudii.mail.mail.graph

import android.database.sqlite.SQLiteException
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.reportCause
import com.prudii.mail.mail.net.reportTrouble
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

private const val DAY_MILLIS = 24 * 60 * 60 * 1000L
private const val WINDOW_MILLIS = 90 * DAY_MILLIS
private const val CHECK_EVERY_MILLIS = 60 * 60 * 1000L
private const val OLDER = 200
private const val CLEANUP_CHUNK = 100

/** Fixed names that hold in every language; the id behind each is asked once a day. */
private val ROLE_NAMES = linkedMapOf(
    "inbox" to FolderRole.INBOX,
    "archive" to FolderRole.ARCHIVE,
    "deleteditems" to FolderRole.TRASH,
    "sentitems" to FolderRole.SENT,
    "drafts" to FolderRole.DRAFTS,
    "junkemail" to FolderRole.SPAM,
)

/** Not shown: the outbox, recorded conversations, sync problems (with their subfolders) and the root of search folders. */
private val HIDDEN_NAMES = listOf("outbox", "conversationhistory", "syncissues", "searchfolders",
    "recoverableitemsdeletions", "recoverableitemspurges", "recoverableitemsversions")
private val WELL_KNOWN_NAMES = ROLE_NAMES.keys.toList() + HIDDEN_NAMES

/**
 * Fetches an Outlook account over Microsoft Graph into the database. Never holds a lock itself: the caller wraps a
 * call in `AccountLocks.withAccount`. Errors carry no server text and no mail data.
 *
 * Per folder the cursors of [FolderEntity] mean: [FolderEntity.syncLink] is the link to go on with (a next link in a
 * round, a delta link after it), `syncedUpTo` is 1 once a page is stored, `backfillTo` is 1 until the first round ends
 * and 0 after it, `reloadSince` marks a round after a lost delta link, `flagsCheckedAt` is the time of the last
 * complete check (null while a round is open), `serverMessages` and `serverUidNext` hold the total and the unread
 * count the server reported then.
 */
class GraphSyncer(
    private val calls: GraphCalls,
    private val store: MailStore,
    private val db: AppDatabase,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit,
    private val onStep: (FolderStep) -> Unit = {},
) : MailboxSyncer {
    private class Layout(val visible: List<GraphFolder>, val roles: Map<String, FolderRole>, val hidden: Set<String>)
    private class Known(val byPath: Map<String, FolderEntity>, val hidden: Set<String>)
    private class WellKnown(val at: Long, val ids: Map<String, String>)

    private val wellKnownCache = ConcurrentHashMap<String, WellKnown>()

    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult =
        guarded<SyncResult>(SyncResult.NeedsLogin, { SyncResult.RetryLater(it) }, SyncResult.Failed) { syncAccount(accountId, scope) }

    /** A folder the user has just opened. */
    override suspend fun syncFolder(accountId: String, folderId: Long): SyncResult =
        guarded<SyncResult>(SyncResult.NeedsLogin, { SyncResult.RetryLater(it) }, SyncResult.Failed) {
            val folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable }
                ?: return@guarded SyncResult.Ok(0)
            var known: Known? = null
            syncOne(accountId, folder, null) { known ?: knownFolders(accountId).also { known = it } }
            // The marks stay: only a normal run reports the count, so that an aborted run's news is not lost here.
            SyncResult.Ok(0)
        }

    /**
     * 200 more, below the folder's lower bound ([FolderEntity.olderBound]; for a folder from before that field the oldest
     * stored mail; from the top if there is none). Mails of the same second as the bound may be stored already: the page
     * is asked for that many more, and rows that exist are skipped by their id.
     */
    override suspend fun loadOlder(accountId: String, folderId: Long): OlderResult =
        guarded<OlderResult>(OlderResult.NEEDS_LOGIN, { OlderResult.FAILED }, OlderResult.FAILED) {
            val start = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId && it.selectable }
            if (start == null || start.syncedUpTo == null) return@guarded OlderResult.FAILED
            val mails = db.mailDao()
            val oldest = start.olderBound ?: mails.oldestReceived(folderId)
            val before = oldest ?: clock()
            val same = if (oldest == null) 0 else mails.countReceivedAt(folderId, oldest)
            var loaded = 0
            var link: String? = null
            while (loaded < OLDER) {
                val at = link
                val page = calls.call(accountId) { token -> older(token, start.path, before, OLDER + same, at) }
                val unknown = page.mails.map { it.mail }.filter { mails.byAccountRemote(accountId, it.remoteId) == null }
                val fresh = unknown.take(OLDER - loaded)
                if (fresh.isNotEmpty()) {
                    val current = db.folderDao().folder(folderId) ?: return@guarded OlderResult.FAILED
                    store.putAccountPage(current, fresh, clock())
                    loaded += fresh.size
                }
                // The bound follows what this page covered, down to the last mail taken if the page was cut short.
                val reached = if (unknown.size > fresh.size) fresh.last().receivedAt else page.mails.minOfOrNull { it.mail.receivedAt }
                if (reached != null) db.folderDao().lowerOlderBound(folderId, reached)
                link = page.nextLink
                if (link == null || page.mails.isEmpty()) break
            }
            if (loaded > 0) OlderResult.LOADED else OlderResult.NONE_LEFT
        }

    private suspend fun <T> guarded(onLogin: T, onBusy: (Long) -> T, onFailed: T, work: suspend () -> T): T {
        try {
            return work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GraphLoginException) {
            reportCause(e.causeWord())
            return onLogin
        } catch (e: GraphBusyException) {
            reportCause(e.causeWord())
            return onBusy(clock() + (e.retryAfterSeconds ?: 60L).coerceIn(0L, 3600L) * 1000)
        } catch (e: GraphUnavailableException) {
            reportCause(e.causeWord())
            reportTrouble(e.trouble)
            onTrouble(e.trouble)
            return onFailed
        } catch (e: GraphException) {
            reportCause(e.causeWord())
            return onFailed
        } catch (e: SQLiteException) {
            // A full disk or a broken file: the links stand where the last page left them.
            reportCause("db-" + e.javaClass.simpleName)
            return onFailed
        }
    }

    private suspend fun syncAccount(accountId: String, scope: FetchScope): SyncResult {
        val layout = layout(accountId)
        val remote = layout.visible.map { RemoteFolder(it.id, it.name, layout.roles[it.id] ?: FolderRole.CUSTOM, true) }
        // Without an inbox the list is not trusted: putFolders would drop folders.
        if (remote.none { it.role == FolderRole.INBOX }) return SyncResult.Failed
        val stored = store.putFolders(accountId, remote)
        if (stored.isEmpty()) return SyncResult.Ok(0)
        val known = Known(stored.associateBy { it.path }, layout.hidden)
        val counts = layout.visible.associateBy { it.id }
        val inbox = stored.firstOrNull { it.role == FolderRole.INBOX }
        var inboxFailed = false
        // The inbox always goes first; the sort is stable.
        for (folder in stored.sortedBy { if (it.role == FolderRole.INBOX) 0 else 1 }) {
            val counted = counts[folder.path]
            if (scope == FetchScope.CORE && folder.role != FolderRole.INBOX && folder.role != FolderRole.SPAM &&
                folder.syncedUpTo != null && folder.backfillTo == 0L && folder.reloadSince == null
            ) continue
            if (folder.role != FolderRole.INBOX && !isDue(folder, counted)) continue
            try {
                syncOne(accountId, folder, counted) { known }
            } catch (e: GraphException) {
                reportCause((if (folder.role == FolderRole.INBOX) "inbox-" else "folder-") + e.causeWord())
                // A login or a pause concerns the whole account; anything else only this folder. Once the inbox is
                // done and has news, the count is handed over now rather than with a retry that may be far off.
                if ((e is GraphLoginException || e is GraphBusyException) && !(folder.role != FolderRole.INBOX && hasNews(accountId))) throw e
                if (e is GraphLoginException || e is GraphBusyException) break
                if (e is GraphUnavailableException) {
                    reportTrouble(e.trouble)
                    onTrouble(e.trouble)
                }
                if (folder.role == FolderRole.INBOX) inboxFailed = true
            } catch (e: SQLiteException) {
                reportCause("db-" + e.javaClass.simpleName)
                if (folder.role == FolderRole.INBOX || !hasNews(accountId)) throw e
                break
            }
        }
        // The marks stay on the rows until here: a run that is cancelled or fails leaves them for the next one.
        return if (inboxFailed) SyncResult.Failed else SyncResult.Ok(store.unannounced(accountId).size)
    }

    private suspend fun hasNews(accountId: String): Boolean = store.unannounced(accountId).isNotEmpty()

    /** Other folders only when their numbers changed, a round is open or the last check is over an hour old. */
    private fun isDue(folder: FolderEntity, counted: GraphFolder?): Boolean {
        val checked = folder.flagsCheckedAt
        if (folder.syncedUpTo == null || folder.backfillTo != 0L || folder.reloadSince != null || checked == null) return true
        if (clock() - checked > CHECK_EVERY_MILLIS) return true
        return counted != null && (folder.serverMessages != counted.total || folder.serverUidNext != counted.unread.toLong())
    }

    private suspend fun layout(accountId: String): Layout {
        val folders = calls.call(accountId) { token -> folders(token) }
        val listed = folders.map { it.id }.toSet()
        var cached = wellKnownCache[accountId]
            ?.takeIf { clock() - it.at <= DAY_MILLIS && it.ids["inbox"]?.let { id -> id in listed } == true }
        if (cached == null) {
            cached = WellKnown(clock(), calls.call(accountId) { token -> wellKnown(token, WELL_KNOWN_NAMES) })
            wellKnownCache[accountId] = cached
        }
        val ids = cached.ids
        val roles = ROLE_NAMES.mapNotNull { (name, role) -> ids[name]?.let { it to role } }.toMap()
        val roots = HIDDEN_NAMES.mapNotNull { ids[it] }.toSet()
        val parents = folders.associate { it.id to it.parentId }
        fun hidden(id: String): Boolean {
            var current: String? = id
            var steps = 0
            while (current != null && steps++ < 64) {
                if (current in roots) return true
                current = parents[current]
            }
            return false
        }
        val hidden = folders.filter { hidden(it.id) }.map { it.id }.toSet() + roots
        return Layout(folders.filter { it.id !in hidden }, roles, hidden)
    }

    private suspend fun knownFolders(accountId: String): Known {
        val layout = layout(accountId)
        return Known(db.folderDao().folders(accountId).associateBy { it.path }, layout.hidden)
    }

    /**
     * Runs one folder through its round. New mails of the inbox are marked as not yet announced, except in the first
     * round and in a round after a lost link; the caller reports them and clears the mark with `announced`.
     */
    private suspend fun syncOne(accountId: String, start: FolderEntity, counted: GraphFolder?, known: suspend () -> Known) {
        var folder = start
        if (start.syncedUpTo == null || start.backfillTo != 0L) onStep(FolderStep(accountId, start.id))
        val firstRound = start.backfillTo != 0L && start.reloadSince == null
        val announcing = start.role == FolderRole.INBOX && start.backfillTo == 0L
        var link = folder.syncLink
        var reload = folder.reloadSince
        if (link == null && reload == null && folder.syncedUpTo != null) {
            // The link is lost without a trace: a full round, as after a 410.
            reload = clock()
            db.folderDao().updateReload(folder.id, reload)
        }
        var restarted = false
        var marked = false
        while (true) {
            val at = link
            val since = (reload ?: clock()) - WINDOW_MILLIS
            val path = folder.path
            val page = try {
                calls.call(accountId) { token -> delta(token, path, at, since) }
            } catch (_: DeltaExpiredException) {
                if (restarted || at == null) throw GraphUnavailableException(ConnectionTrouble.SERVER)
                restarted = true
                reload = clock()
                link = null
                db.folderDao().updateLinkCursors(folder.id, null, folder.syncedUpTo, folder.backfillTo)
                db.folderDao().updateReload(folder.id, reload)
                folder = folder.copy(syncLink = null, reloadSince = reload)
                continue
            }
            val following = page.nextLink
            val delta = page.deltaLink
            if (following == null && delta == null) throw GraphUnavailableException(ConnectionTrouble.SERVER)
            // Gone from here: deleted, or moved. The answer comes before anything is stored, so a failure keeps the link.
            val rows = page.removedIds.mapNotNull { db.mailDao().byAccountRemote(accountId, it) }.filter { it.folderId == folder.id }
            settle(accountId, folder, rows, known)
            val updated = folder.copy(
                syncLink = following ?: delta,
                syncedUpTo = folder.syncedUpTo ?: 1L,
                backfillTo = if (following == null) 0L else folder.backfillTo ?: 1L,
            )
            store.putAccountPage(updated, page.mails.map { it.mail }, reload ?: clock(), announce = announcing && reload == null)
            // Only the first round lowers the bound of "load older"; moved-in mails never do.
            if (firstRound && reload == null) page.mails.minOfOrNull { it.mail.receivedAt }?.let { db.folderDao().lowerOlderBound(folder.id, it) }
            folder = updated
            if (following == null) break
            link = following
            if (!marked) {
                // An open round must not wait for the hourly check.
                stamp(folder.id, null, done = false)
                marked = true
            }
        }
        if (reload != null) {
            cleanup(accountId, folder, reload, known)
            db.folderDao().updateReload(folder.id, null)
        }
        stamp(folder.id, counted, done = true)
    }

    /** After a lost link: rows no round has seen since are asked for. Gone ones go, moved ones follow their mail. */
    private suspend fun cleanup(accountId: String, folder: FolderEntity, since: Long, known: suspend () -> Known) {
        val handled = HashSet<Long>()
        while (true) {
            val rows = db.mailDao().unseenSince(folder.id, since, CLEANUP_CHUNK).filter { handled.add(it.id) }
            if (rows.isEmpty()) return
            for (kept in settle(accountId, folder, rows, known)) db.mailDao().setSeenAt(kept.id, since)
        }
    }

    /**
     * Asks the server where [rows] of [folder] are. A mail that is elsewhere takes its row along with its waiting
     * actions, one that is gone loses it (the actions fail). Returns the rows that are still here. If any answer is
     * missing or leads to a folder that is not known, nothing is changed and the call throws.
     */
    private suspend fun settle(accountId: String, folder: FolderEntity, rows: List<MailEntity>, known: suspend () -> Known): List<MailEntity> {
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it.remoteId!! }
        val places = calls.call(accountId) { token -> places(token, ids) }
        val stays = ArrayList<MailEntity>()
        val moves = ArrayList<Pair<MailEntity, FolderEntity>>()
        val removes = ArrayList<MailEntity>()
        for (row in rows) {
            val id = row.remoteId!!
            if (!places.containsKey(id)) throw GraphUnavailableException(ConnectionTrouble.SERVER)
            val place = places[id]
            if (place == null) {
                removes += row
            } else if (place.folderId == folder.path) {
                stays += row
            } else {
                val all = known()
                val target = all.byPath[place.folderId]
                when {
                    target != null -> moves += row to target
                    // Outbox and the like: not shown, so the mail is no longer here for us.
                    place.folderId in all.hidden -> removes += row
                    // Neither listed nor hidden (Recoverable Items and the like, or made a moment ago): not here for us.
                    // A new folder brings the mail back with its own first round.
                    else -> removes += row
                }
            }
        }
        for ((row, target) in moves) store.moveMail(row.id, target.id, row.remoteId!!)
        for (row in removes) store.removeMail(row.id)
        return stays
    }

    /** Writes the check time and, with [counted], the numbers it was made at; keeps every cursor as it is. */
    private suspend fun stamp(folderId: Long, counted: GraphFolder?, done: Boolean) {
        val folder = db.folderDao().folder(folderId) ?: return
        val now = clock()
        db.folderDao().updateCursors(
            folder.id, folder.uidValidity, folder.syncedUpTo, folder.backfillTo,
            if (done && counted != null) counted.unread.toLong() else folder.serverUidNext,
            if (done && counted != null) counted.total else folder.serverMessages,
            if (done) now else null,
            if (done) now else folder.syncedAt,
        )
    }
}

/** Which kind of answer ended a call, for the fetch log: names and numbers only, never a link or a server text. */
internal fun GraphException.causeWord(): String = when (this) {
    is GraphLoginException -> "graph-login"
    is DeltaExpiredException -> "graph-delta-expired"
    is GraphBusyException -> "graph-busy"
    is GraphUnavailableException -> "graph-" + trouble.name + if (reached) "-reached" else ""
    is GraphGoneException -> "graph-gone"
    is GraphRefusedException -> "graph-refused-$code" + (call?.let { "-$it" } ?: "") + (graphCode?.let { "-$it" } ?: "")
    is GraphStatusException -> "graph-status-$code"
}
