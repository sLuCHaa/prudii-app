package com.prudii.mail.mail

/**
 * [knownAttempts] > 0: an earlier try may have reached the server. [remoteId] is empty for a mail that lost its number.
 * [uidValidity]: the state of the folder in which an IMAP number was read; null if not known.
 */
data class RemoteMailRef(
    val folderPath: String,
    val remoteId: String,
    val messageId: String?,
    val knownAttempts: Int,
    val gmailId: String? = null,
    val uidValidity: Long? = null,
) {
    // Folder names and ids may hold personal data; they never reach a log through here.
    override fun toString() = "RemoteMailRef(redacted)"
}

sealed interface ActionResult {
    data object Done : ActionResult

    /** The mail is not there any more. */
    data object Gone : ActionResult

    /** Counts as an attempt. */
    data object Refused : ActionResult

    /** Network, time limit, server busy. */
    data object RetryLater : ActionResult
    data object NeedsLogin : ActionResult

    /** The mail is in the target folder now, under this id. */
    data class Moved(val remoteId: String) : ActionResult {
        // Ids may hold personal data.
        override fun toString() = "Moved(redacted)"
    }

    /** The server asks for a break; ends the run, no attempt counted. */
    data class Pause(val notBeforeMillis: Long) : ActionResult
}

interface RemoteActions {
    suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean): ActionResult
    suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean): ActionResult
    suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String): ActionResult

    /** Deletes for good. Moving to the trash is [move]. */
    suspend fun delete(accountId: String, mail: RemoteMailRef): ActionResult

    /**
     * Deletes every mail of the trash folder at [folderPath] for good, the ones the device never loaded too. Never for
     * another folder: the caller passes the trash of the account and nothing else.
     */
    suspend fun emptyTrash(accountId: String, folderPath: String): ActionResult
}
