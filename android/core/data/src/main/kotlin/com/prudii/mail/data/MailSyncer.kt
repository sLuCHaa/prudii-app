package com.prudii.mail.data

sealed interface SyncResult {
    data class Ok(val newMails: Int) : SyncResult

    /** Do not try again before [notBeforeMillis] (epoch millis). */
    data class RetryLater(val notBeforeMillis: Long) : SyncResult

    /** The server refused the login; the account pauses until new credentials are saved. */
    data object NeedsLogin : SyncResult

    data object Failed : SyncResult
}

/** What came of loading mails that are older than the stored ones. */
enum class OlderResult {
    LOADED,

    /** The server has none. */
    NONE_LEFT,

    /** It is not known whether there are any. */
    FAILED,

    /** The server refused the login. */
    NEEDS_LOGIN,
}

/** How much one background run fetches. */
enum class FetchScope {
    ALL,

    /** Inbox and spam, and folders whose first fetch is not done. */
    CORE,
}

/**
 * Fetches one account. Called for several accounts in parallel, never twice at once for
 * the same one. Must react to cancellation: a blocked call holds up every later sync.
 */
interface MailSyncer {
    suspend fun sync(accountId: String, scope: FetchScope = FetchScope.ALL): SyncResult
}

interface MailboxSyncer : MailSyncer {
    /** A folder the user has just opened. */
    suspend fun syncFolder(accountId: String, folderId: Long): SyncResult

    suspend fun loadOlder(accountId: String, folderId: Long): OlderResult
}
