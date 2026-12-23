package com.prudii.mail.compose

import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.MAX_FILES_BYTES
import com.prudii.mail.data.db.FileState
import com.prudii.mail.rules.usableAddress

/** Why a mail cannot go out yet. The draft stays open and the screen names the reason. */
sealed interface SendBlocker {
    data object NoRecipient : SendBlocker
    data class BadRecipient(val address: String) : SendBlocker {
        override fun toString() = "BadRecipient(redacted)"
    }
    data object FileLoading : SendBlocker
    data object FileFailed : SendBlocker
    data object TooLarge : SendBlocker
    data object NoServer : SendBlocker
}

/**
 * Null: the mail may be queued. A mail needs one recipient in To, Cc or Bcc (a mail to Bcc only is fine); every address must be
 * usable, or the mail builder would refuse it. An empty subject does not stop.
 */
fun sendBlocker(draft: DraftWithFiles, account: SenderAccount): SendBlocker? {
    val all = draft.draft.to + draft.draft.cc + draft.draft.bcc
    if (all.isEmpty()) return SendBlocker.NoRecipient
    all.firstOrNull { usableAddress(it.address) == null }?.let { return SendBlocker.BadRecipient(it.address) }
    if (draft.files.any { it.state == FileState.LOADING }) return SendBlocker.FileLoading
    if (draft.files.any { it.state == FileState.FAILED }) return SendBlocker.FileFailed
    val bytes = draft.files.sumOf { if (it.useOriginal) it.originalBytes ?: it.bytes else it.bytes }
    if (bytes > MAX_FILES_BYTES) return SendBlocker.TooLarge
    if (!account.canSend) return SendBlocker.NoServer
    return null
}
