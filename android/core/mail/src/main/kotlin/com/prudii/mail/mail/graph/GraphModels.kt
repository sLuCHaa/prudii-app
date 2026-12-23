package com.prudii.mail.mail.graph

import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail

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
}
