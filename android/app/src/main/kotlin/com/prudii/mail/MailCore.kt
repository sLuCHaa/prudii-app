package com.prudii.mail

import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountInfo
import com.prudii.mail.data.db.AccountMirror
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.sync.MailActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A folder that was fetched less than this ago is not fetched again when it is opened. */
private const val FRESH_MILLIS = 60_000L

/**
 * The mail side of the app: what the screens read, what the user does, and the fetches that they start.
 * Fetching of whole accounts is done by the syncer of the sync core; this class only does the work that a screen starts.
 */
class MailCore(
    val db: AppDatabase,
    val repository: MailRepository,
    val actions: MailActions,
    /** The syncer for a kind of account; null if there is none. */
    private val syncers: (AccountKind) -> MailboxSyncer?,
    private val locks: AccountLocks,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Told what a fetch of an opened folder found, and of a login that was refused for older mails. */
    private val onResult: (accountId: String, result: SyncResult, loginVersionBefore: Int) -> Unit = { _, _, _ -> },
    /** The version of the login, to be read before a call; see [onResult]. */
    private val loginVersion: (accountId: String) -> Int = { 0 },
    /** An account whose login was refused is not tried again until the user has signed in anew. */
    private val needsLogin: (accountId: String) -> Boolean = { false },
    /** An account whose server asked for a break is not tried before it is over. */
    private val onHold: (accountId: String) -> Boolean = { false },
    /** For the work that a screen starts; must allow blocking calls. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Fetches the folder if it is older than a minute. */
    suspend fun openFolder(folderId: Long) = withContext(dispatcher) { fetchIfOld(folderId) }

    /** The same for every folder of this kind in all accounts, e.g. all inboxes. */
    suspend fun openAll(role: FolderRole) = withContext(dispatcher) {
        repository.folders().first().filter { it.role == role }.forEach { fetchIfOld(it.id) }
    }

    private suspend fun syncerOf(accountId: String): MailboxSyncer? {
        val kind = db.accountDao().accounts().find { it.id == accountId }?.kind ?: return null
        return syncers(kind)
    }

    private suspend fun fetchIfOld(folderId: Long) {
        val folder = db.folderDao().folder(folderId) ?: return
        val at = folder.syncedAt
        if (at != null && clock() - at in 0 until FRESH_MILLIS) return
        if (needsLogin(folder.accountId) || onHold(folder.accountId)) return
        val syncer = syncerOf(folder.accountId) ?: return
        try {
            val result = locks.withAccount(folder.accountId) {
                val version = loginVersion(folder.accountId)
                syncer.syncFolder(folder.accountId, folderId) to version
            }
            onResult(folder.accountId, result.first, result.second)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Folder not fetched: ${e.javaClass.simpleName}")
        }
    }

    /** Several folders have one answer: what came counts most, then what went wrong. */
    suspend fun loadOlder(scope: MailScope): OlderResult = withContext(dispatcher) { older(scope) }

    private suspend fun older(scope: MailScope): OlderResult = when (scope) {
        is MailScope.Folder -> olderIn(scope.id)
        is MailScope.AllOf -> {
            val results = repository.folders().first().filter { it.role == scope.role }.map { olderIn(it.id) }
            when {
                OlderResult.LOADED in results -> OlderResult.LOADED
                OlderResult.FAILED in results -> OlderResult.FAILED
                else -> OlderResult.NONE_LEFT
            }
        }
        is MailScope.Starred -> OlderResult.NONE_LEFT
    }

    private suspend fun olderIn(folderId: Long): OlderResult {
        val accountId = db.folderDao().folder(folderId)?.accountId ?: return OlderResult.FAILED
        if (needsLogin(accountId)) return OlderResult.FAILED
        val syncer = syncerOf(accountId) ?: return OlderResult.FAILED
        var version = 0
        try {
            val result = locks.withAccount(accountId) {
                version = loginVersion(accountId)
                syncer.loadOlder(accountId, folderId)
            }
            if (result != OlderResult.NEEDS_LOGIN) return result
            // The screen shows a failure; the account screen tells the rest.
            onResult(accountId, SyncResult.NeedsLogin, version)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Older mails not loaded: ${e.javaClass.simpleName}")
        }
        return OlderResult.FAILED
    }

    private companion object {
        const val TAG = "MailCore"
    }
}

/**
 * Keeps the account rows of the database as the account settings say. It always looks at the current settings,
 * so that a late update can not bring back an account that was just deleted. Damaged settings read as no
 * accounts, which must never delete anything: only [delete] does.
 */
class AccountMirrorGate(
    private val mirror: AccountMirror,
    private val current: () -> List<AccountInfo>,
) {
    private val mutex = Mutex()

    suspend fun syncAll() = mutex.withLock {
        val all = current()
        if (all.isNotEmpty()) mirror.update(all)
    }

    suspend fun ensure(accountId: String) = mutex.withLock {
        val one = current().filter { it.id == accountId }
        if (one.isNotEmpty()) mirror.update(one)
    }

    /** Call after the account has left the settings. */
    suspend fun delete(accountId: String) = mutex.withLock { mirror.delete(accountId) }
}
