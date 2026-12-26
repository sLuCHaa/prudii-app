package com.prudii.mail.mail.graph

import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail
import com.prudii.mail.mail.SinkException
import com.prudii.mail.mail.send.ComposedFile
import java.io.File
import java.io.OutputStream

/** Names and links stay out of [toString]. */
data class GraphFolder(val id: String, val name: String, val parentId: String?, val total: Int, val unread: Int) {
    override fun toString() = "GraphFolder(redacted)"
}

data class GraphMail(val folderId: String, val mail: NewMail) {
    override fun toString() = "GraphMail(redacted)"
}

data class MailPage(
    val mails: List<GraphMail>,
    val removedIds: List<String>,
    val nextLink: String?,
    val deltaLink: String?,
) {
    override fun toString() = "MailPage(mails=${mails.size}, removed=${removedIds.size})"
}

data class MailPlace(val folderId: String, val flags: MailFlags) {
    override fun toString() = "MailPlace(redacted)"
}

/** Where a message is. [isDraft] false: it has been sent (or never was a draft). */
data class DraftState(val isDraft: Boolean, val folderId: String) {
    override fun toString() = "DraftState(redacted)"
}

/** Bigger MIME text is not sent as a whole; the files go one by one. */
const val MIME_LIMIT = 3_000_000L

interface GraphMailClient {
    /** All folders with their children, without search folders. */
    suspend fun folders(token: String): List<GraphFolder>

    /** Well-known name → folder id; missing ones are left out. */
    suspend fun wellKnown(token: String, names: List<String>): Map<String, String>

    /** [link] null starts a round with mails since [sinceMillis]. */
    suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage
    suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage

    /** Id → place; ids answered with 404 map to null. Any other error throws. */
    suspend fun places(token: String, ids: List<String>): Map<String, MailPlace?>
    suspend fun setRead(token: String, id: String, read: Boolean)
    suspend fun setStarred(token: String, id: String, starred: Boolean)

    /** Returns the id after the move. */
    suspend fun move(token: String, id: String, folderId: String): String
    suspend fun delete(token: String, id: String)

    /** Deletes every mail of the folder, however many; returns how many went. */
    suspend fun emptyFolder(token: String, folderId: String): Int = throw UnsupportedOperationException("emptyFolder")

    /** The whole mail again (text, HTML, headers, attachments); null if it is gone. */
    suspend fun message(token: String, id: String): NewMail? = throw UnsupportedOperationException("message")

    /** Writes the decoded bytes of one attachment to [out]. A write error of [out] stays a [SinkException]. */
    suspend fun attachment(token: String, messageId: String, attachmentId: String, out: OutputStream): Unit =
        throw UnsupportedOperationException("attachment")

    /** Creates a draft from the MIME text in [mime]; returns its immutable id. */
    suspend fun createDraft(token: String, mime: File): String = throw UnsupportedOperationException("createDraft")

    /** Adds one file to a draft: directly below 3 MB, over an upload session above. */
    suspend fun addFile(token: String, draftId: String, file: ComposedFile): Unit = throw UnsupportedOperationException("addFile")

    /** Exactly one request, never repeated by OkHttp. 202 is the only success; any other answer is a [GraphStatusException]. */
    suspend fun sendDraft(token: String, draftId: String): Unit = throw UnsupportedOperationException("sendDraft")

    /** Null: gone. */
    suspend fun draftState(token: String, id: String): DraftState? = throw UnsupportedOperationException("draftState")

    /** Messages with this Message-ID, in any folder. */
    suspend fun idsByMessageId(token: String, messageId: String): List<Pair<String, DraftState>> =
        throw UnsupportedOperationException("idsByMessageId")

    /** The last 50 messages of Sent Items that carry a header with this value. */
    suspend fun idsByOwnHeader(token: String, value: String): List<String> = throw UnsupportedOperationException("idsByOwnHeader")
}
