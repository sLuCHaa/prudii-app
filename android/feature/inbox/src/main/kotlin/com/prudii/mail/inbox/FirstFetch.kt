package com.prudii.mail.inbox

import com.prudii.mail.data.db.FolderRole

enum class FetchPhase { SEARCHING, RUNNING, WAITING, FAILED, DONE }

/** How the first fetch of one account stands. */
data class FirstFetch(
    val accountId: String,
    val phase: FetchPhase,
    /** Folders that are finished, of [folders]. Both 0 for POP3 and while they are searched for. */
    val foldersDone: Int,
    val folders: Int,
    val mails: Int,
    /** The folder being loaded; null if none is known. */
    val folder: CurrentFolder?,
    val pop3: Boolean,
)

/** [loaded] and [total] are null if the server does not tell. */
data class CurrentFolder(val name: String, val role: FolderRole, val loaded: Int?, val total: Int?)
