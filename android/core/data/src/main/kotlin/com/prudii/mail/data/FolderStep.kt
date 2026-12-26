package com.prudii.mail.data

/** Where the first fetch of a folder stands. [loaded] and [total] are null if the server does not tell. */
data class FolderStep(val accountId: String, val folderId: Long, val loaded: Int? = null, val total: Int? = null)
