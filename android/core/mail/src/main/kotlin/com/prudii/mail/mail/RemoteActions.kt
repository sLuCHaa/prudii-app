package com.prudii.mail.mail

/** [knownAttempts] > 0: an earlier try may have reached the server. */
data class RemoteMailRef(val folderPath: String, val remoteId: String, val messageId: String?, val knownAttempts: Int) {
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
}

interface RemoteActions {
    suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean): ActionResult
    suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean): ActionResult
    suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String): ActionResult

    /** Deletes for good. Moving to the trash is [move]. */
    suspend fun delete(accountId: String, mail: RemoteMailRef): ActionResult
}
