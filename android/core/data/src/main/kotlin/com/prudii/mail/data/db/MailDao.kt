package com.prudii.mail.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.MailRow
import kotlinx.coroutines.flow.Flow

/** The value a waiting READ or STAR action gives; otherwise the stored one. */
internal const val READ_M = "COALESCE((SELECT o.value FROM pending_ops o WHERE o.mailId = m.id AND o.type = 'READ'), m.read)"
internal const val STAR_M = "COALESCE((SELECT o.value FROM pending_ops o WHERE o.mailId = m.id AND o.type = 'STAR'), m.starred)"
internal const val VISIBLE_M = "NOT EXISTS (SELECT 1 FROM pending_ops h WHERE h.type IN ('MOVE', 'DELETE', 'EMPTY_TRASH') AND " +
    "(h.mailId = m.id OR h.targetFolderId = m.folderId AND h.type = 'EMPTY_TRASH'))"
internal const val STAR_X ="COALESCE((SELECT o.value FROM pending_ops o WHERE o.mailId = x.id AND o.type = 'STAR'), x.starred)"
internal const val VISIBLE_X = "NOT EXISTS (SELECT 1 FROM pending_ops h WHERE h.type IN ('MOVE', 'DELETE', 'EMPTY_TRASH') AND " +
    "(h.mailId = x.id OR h.targetFolderId = x.folderId AND h.type = 'EMPTY_TRASH'))"

private const val SELECT_ROW =
    "SELECT m.id AS id, m.accountId AS accountId, a.color AS accountColor, m.fromName AS fromName, m.fromAddress AS fromAddress, " +
        "m.subject AS subject, m.preview AS preview, m.receivedAt AS receivedAt, " + READ_M + " AS read, " + STAR_M + " AS starred, " +
        "(m.attachments <> '[]') AS hasAttachments, f.role AS folder " +
        "FROM mails m JOIN accounts a ON a.id = m.accountId JOIN folders f ON f.id = m.folderId "
private const val FILTER =
    " AND (:filter = 0 OR (:filter = 1 AND " + READ_M + " = 0) OR (:filter = 2 AND " + STAR_M + " = 1) OR (:filter = 3 AND m.attachments <> '[]')) "
/** The inbox leaves starred mails to the starred list; the "starred" filter still asks for exactly them. */
private const val HIDE = " AND (:hideStarred = 0 OR f.role <> 'INBOX' OR :filter = 2 OR " + STAR_M + " = 0) "
private const val ORDER = " ORDER BY m.receivedAt DESC, m.id DESC"

/** Starred, not in trash or spam, not hidden; a Gmail mail counts once, in the copy with the lowest id. */
internal const val STARRED_ONCE =
    STAR_M + " = 1 AND f.role NOT IN ('TRASH', 'SPAM') AND " + VISIBLE_M +
        " AND (m.gmailId IS NULL OR NOT EXISTS (SELECT 1 FROM mails x JOIN folders fx ON fx.id = x.folderId " +
        "WHERE x.accountId = m.accountId AND x.gmailId = m.gmailId AND x.id < m.id AND " + STAR_X + " = 1 AND fx.role NOT IN ('TRASH', 'SPAM') AND " + VISIBLE_X + "))"

/** Kept apart so the plan of the folder list can be checked. */
internal const val FOLDER_LIST_SQL = SELECT_ROW + "WHERE m.folderId = :folderId AND " + VISIBLE_M + FILTER + HIDE + ORDER

private const val ROLE_WHERE =
    "WHERE f.role = :role AND " + VISIBLE_M +
        " AND (m.gmailId IS NULL OR NOT EXISTS (SELECT 1 FROM mails x JOIN folders fx ON fx.id = x.folderId " +
        "WHERE x.accountId = m.accountId AND x.gmailId = m.gmailId AND x.id < m.id AND fx.role = :role AND " + VISIBLE_X + "))" + FILTER + HIDE
/** Kept apart so the plan of the list of all folders of a kind can be checked. */
internal const val ROLE_LIST_SQL = SELECT_ROW + ROLE_WHERE + ORDER

private const val AT = "(SELECT receivedAt FROM mails WHERE id = :id)"
private const val OLDER = " AND (m.receivedAt < " + AT + " OR (m.receivedAt = " + AT + " AND m.id < :id))"
private const val NEWER = " AND (m.receivedAt > " + AT + " OR (m.receivedAt = " + AT + " AND m.id > :id))"
private const val ORDER_ASC = " ORDER BY m.receivedAt ASC, m.id ASC LIMIT 1"
private const val NEIGHBOUR_SELECT = "SELECT m.id FROM mails m JOIN accounts a ON a.id = m.accountId JOIN folders f ON f.id = m.folderId "

/** Where the search looks: not spam or trash, unless asked for; Gmail copies count once; the filters of the search. */
private const val SEARCH_WHERE =
    " AND " + VISIBLE_M + " AND (f.role NOT IN ('TRASH', 'SPAM') OR f.role = :from) AND (:accountId IS NULL OR m.accountId = :accountId) " +
        "AND (:since IS NULL OR m.receivedAt >= :since) AND (:unread = 0 OR " + READ_M + " = 0) AND (:files = 0 OR m.attachments <> '[]') " +
        "AND (m.gmailId IS NULL OR NOT EXISTS (SELECT 1 FROM mails x JOIN folders fx ON fx.id = x.folderId " +
        "WHERE x.accountId = m.accountId AND x.gmailId = m.gmailId AND x.id < m.id AND " + VISIBLE_X +
        " AND (fx.role NOT IN ('TRASH', 'SPAM') OR fx.role = :from))) "
/** Kept apart so the plan of the search can be checked. */
internal const val SEARCH_FTS_SQL =
    SELECT_ROW + "WHERE m.id IN (SELECT docid FROM mail_fts WHERE mail_fts MATCH :match)" + SEARCH_WHERE + ORDER

private const val LIKE_FIELDS = "(m.subject LIKE %s ESCAPE '\\' OR m.fromName LIKE %s ESCAPE '\\' OR m.fromAddress LIKE %s ESCAPE '\\' OR m.preview LIKE %s ESCAPE '\\')"
private fun likeFor(p: String) = LIKE_FIELDS.replace("%s", p)
private const val SEARCH_LIKE_SQL =
    SELECT_ROW + "WHERE " + "(m.subject LIKE :l1 ESCAPE '\\' OR m.fromName LIKE :l1 ESCAPE '\\' OR m.fromAddress LIKE :l1 ESCAPE '\\' OR m.preview LIKE :l1 ESCAPE '\\') AND " +
        "(m.subject LIKE :l2 ESCAPE '\\' OR m.fromName LIKE :l2 ESCAPE '\\' OR m.fromAddress LIKE :l2 ESCAPE '\\' OR m.preview LIKE :l2 ESCAPE '\\') AND " +
        "(m.subject LIKE :l3 ESCAPE '\\' OR m.fromName LIKE :l3 ESCAPE '\\' OR m.fromAddress LIKE :l3 ESCAPE '\\' OR m.preview LIKE :l3 ESCAPE '\\')" +
        SEARCH_WHERE + ORDER

private const val DETAIL =
    "SELECT m.id AS id, m.accountId AS accountId, a.color AS accountColor, m.fromName AS fromName, m.fromAddress AS fromAddress, " +
        "m.subject AS subject, m.preview AS preview, m.receivedAt AS receivedAt, " + READ_M + " AS read, " + STAR_M + " AS starred, " +
        "(m.attachments <> '[]') AS hasAttachments, f.role AS folder, m.recipients AS recipients, COALESCE(b.text, '') AS text, m.attachments AS attachments, b.html AS html, " +
        "m.inlineParts AS inlineParts, m.scamLevel AS scamLevel, m.scamReasons AS scamReasons, m.complete AS complete, m.threadKey AS threadKey " +
        "FROM mails m JOIN accounts a ON a.id = m.accountId JOIN folders f ON f.id = m.folderId LEFT JOIN mail_bodies b ON b.mailId = m.id " +
        "WHERE m.id = :id AND " + VISIBLE_M

/** The part of a body a quote needs; a long body never passes whole through a cursor window. [html] is null above the limit; [htmlStart] is the start of a long html when there is no text. */
data class QuoteBody(val text: String, val textLength: Int, val html: String?, val htmlLength: Int, val htmlStart: String? = null) {
    override fun toString() = "QuoteBody(redacted)"
}

data class MailDetailRow(
    val id: Long, val accountId: String, val accountColor: Int, val fromName: String, val fromAddress: String, val subject: String,
    val preview: String, val receivedAt: Long, val read: Boolean, val starred: Boolean, val hasAttachments: Boolean, val folder: FolderRole,
    val recipients: String, val text: String, val attachments: List<AttachmentInfo>,
    val html: String?, val inlineParts: List<AttachmentInfo>, val scamLevel: String?, val scamReasons: String, val complete: Boolean,
    val threadKey: String?,
)

@Dao
interface MailDao {
    @Query(FOLDER_LIST_SQL)
    fun folderList(folderId: Long, filter: Int, hideStarred: Int): PagingSource<Int, MailRow>

    @Query(ROLE_LIST_SQL)
    fun roleList(role: FolderRole, filter: Int, hideStarred: Int): PagingSource<Int, MailRow>

    @Query(SELECT_ROW + "WHERE (:accountId IS NULL OR m.accountId = :accountId) AND " + STARRED_ONCE + FILTER + ORDER)
    fun starredList(accountId: String?, filter: Int): PagingSource<Int, MailRow>

    /** A list in another order than newest first, built by [MailSortSql]; it follows the same tables as the fixed ones. */
    @RawQuery(observedEntities = [MailEntity::class, FolderEntity::class, AccountEntity::class, PendingOpEntity::class])
    fun sortedList(query: SupportSQLiteQuery): PagingSource<Int, MailRow>

    @RawQuery
    suspend fun sortedNeighbour(query: SupportSQLiteQuery): Long?

    @Query(SEARCH_FTS_SQL)
    fun searchFts(match: String, from: FolderRole?, accountId: String?, since: Long?, unread: Int, files: Int): PagingSource<Int, MailRow>

    @Query(SEARCH_LIKE_SQL)
    fun searchLike(l1: String, l2: String, l3: String, from: FolderRole?, accountId: String?, since: Long?, unread: Int, files: Int): PagingSource<Int, MailRow>

    @Query(SELECT_ROW + "WHERE m.id IN (:ids) AND " + VISIBLE_M)
    fun rows(ids: List<Long>): Flow<List<MailRow>>

    @Query(DETAIL)
    fun detail(id: Long): Flow<MailDetailRow?>

    /** The other mails of the conversation of [id] in the same account, oldest first. Not the trash; Gmail copies of one mail count once. */
    @Query(
        SELECT_ROW + "WHERE m.accountId = (SELECT accountId FROM mails WHERE id = :id) AND m.id <> :id AND m.threadKey IS NOT NULL " +
            "AND m.threadKey = (SELECT threadKey FROM mails WHERE id = :id) AND f.role <> 'TRASH' AND " + VISIBLE_M +
            " AND (m.gmailId IS NULL OR (m.gmailId IS NOT (SELECT gmailId FROM mails WHERE id = :id) " +
            "AND NOT EXISTS (SELECT 1 FROM mails x JOIN folders fx ON fx.id = x.folderId WHERE x.accountId = m.accountId AND x.gmailId = m.gmailId " +
            "AND x.id < m.id AND fx.role <> 'TRASH' AND " + VISIBLE_X + "))) ORDER BY m.receivedAt ASC, m.id ASC",
    )
    fun thread(id: Long): Flow<List<MailRow>>

    /** The mail below [id] in the list of the folder with this id (older), or null at the end. [filter] is the ordinal of MailFilter. */
    @Query(NEIGHBOUR_SELECT + "WHERE m.folderId = :folderId AND " + VISIBLE_M + FILTER + HIDE + OLDER + ORDER + " LIMIT 1")
    suspend fun olderInFolder(id: Long, folderId: Long, filter: Int, hideStarred: Int): Long?

    /** The mail above [id] in the list of the folder with this id (newer), or null at the top. */
    @Query(NEIGHBOUR_SELECT + "WHERE m.folderId = :folderId AND " + VISIBLE_M + FILTER + HIDE + NEWER + ORDER_ASC)
    suspend fun newerInFolder(id: Long, folderId: Long, filter: Int, hideStarred: Int): Long?

    /** As [olderInFolder], in the list of all folders of a role; Gmail copies count once. */
    @Query(NEIGHBOUR_SELECT + ROLE_WHERE + OLDER + ORDER + " LIMIT 1")
    suspend fun olderInRole(id: Long, role: FolderRole, filter: Int, hideStarred: Int): Long?

    @Query(NEIGHBOUR_SELECT + ROLE_WHERE + NEWER + ORDER_ASC)
    suspend fun newerInRole(id: Long, role: FolderRole, filter: Int, hideStarred: Int): Long?

    /** The mail below [id] in its folder's list (older), or null at the end. */
    @Query(
        "SELECT m.id FROM mails m WHERE m.folderId = (SELECT folderId FROM mails WHERE id = :id) AND " + VISIBLE_M +
            " AND (m.receivedAt < (SELECT receivedAt FROM mails WHERE id = :id) OR (m.receivedAt = (SELECT receivedAt FROM mails WHERE id = :id) AND m.id < :id))" +
            " ORDER BY m.receivedAt DESC, m.id DESC LIMIT 1",
    )
    suspend fun olderThan(id: Long): Long?

    /** The mail above [id] in its folder's list (newer), or null at the top. */
    @Query(
        "SELECT m.id FROM mails m WHERE m.folderId = (SELECT folderId FROM mails WHERE id = :id) AND " + VISIBLE_M +
            " AND (m.receivedAt > (SELECT receivedAt FROM mails WHERE id = :id) OR (m.receivedAt = (SELECT receivedAt FROM mails WHERE id = :id) AND m.id > :id))" +
            " ORDER BY m.receivedAt ASC, m.id ASC LIMIT 1",
    )
    suspend fun newerThan(id: Long): Long?

    @Query("SELECT * FROM mails WHERE folderId = :folderId AND remoteId = :remoteId")
    suspend fun byRemote(folderId: Long, remoteId: String): MailEntity?

    @Query("SELECT * FROM mails WHERE accountId = :accountId AND remoteId = :remoteId")
    suspend fun byAccountRemote(accountId: String, remoteId: String): MailEntity?

    /** The conversation key of a stored mail of this account with this Message-ID. */
    @Query("SELECT threadKey FROM mails WHERE accountId = :accountId AND messageId = :messageId AND threadKey IS NOT NULL ORDER BY id LIMIT 1")
    suspend fun threadKeyOf(accountId: String, messageId: String): String?

    @Query("UPDATE mails SET folderId = :folderId, remoteId = :remoteId, seenAt = :seenAt, unannounced = 0 WHERE id = :id")
    suspend fun moveTo(id: Long, folderId: Long, remoteId: String, seenAt: Long?)

    @Query("UPDATE mails SET seenAt = :seenAt WHERE id = :id")
    suspend fun setSeenAt(id: Long, seenAt: Long)

    /** Outlook: rows no round since [before] has seen. */
    @Query("SELECT * FROM mails WHERE folderId = :folderId AND remoteId IS NOT NULL AND (seenAt IS NULL OR seenAt < :before) LIMIT :limit")
    suspend fun unseenSince(folderId: Long, before: Long, limit: Int): List<MailEntity>

    @Query("SELECT MIN(receivedAt) FROM mails WHERE folderId = :folderId")
    suspend fun oldestReceived(folderId: Long): Long?

    @Query("SELECT COUNT(*) FROM mails WHERE folderId = :folderId AND receivedAt = :receivedAt")
    suspend fun countReceivedAt(folderId: Long, receivedAt: Long): Int

    /** Marked, still unread and still in an inbox, waiting actions counted; newest first. */
    @Query(
        "SELECT m.id FROM mails m JOIN folders f ON f.id = m.folderId WHERE m.accountId = :accountId AND m.unannounced = 1 " +
            "AND f.role = 'INBOX' AND " + READ_M + " = 0 AND " + VISIBLE_M + " ORDER BY m.receivedAt DESC, m.id DESC",
    )
    suspend fun unannouncedIds(accountId: String): List<Long>

    /** Of these mails the ones that are still unread and in an inbox (waiting actions count). */
    @Query(
        "SELECT m.id FROM mails m JOIN folders f ON f.id = m.folderId WHERE m.id IN (:ids) " +
            "AND f.role = 'INBOX' AND " + READ_M + " = 0 AND " + VISIBLE_M,
    )
    suspend fun unreadInboxAmong(ids: List<Long>): List<Long>

    @Query("UPDATE mails SET unannounced = 0 WHERE id IN (:ids)")
    suspend fun clearUnannounced(ids: List<Long>)

    /** A fetched mail changed on the server: its shown fields follow; flags are not touched. */
    @Query(
        "UPDATE mails SET subject = :subject, fromName = :fromName, fromAddress = :fromAddress, recipients = :recipients, receivedAt = :receivedAt, " +
            "preview = :preview, attachments = :attachments, threadKey = :threadKey, replyTo = :replyTo, headers = :headers, " +
            "inlineParts = :inlineParts, inReplyTo = :inReplyTo, `references` = :references WHERE id = :id",
    )
    suspend fun updateContent(
        id: Long, subject: String, fromName: String, fromAddress: String, recipients: String, receivedAt: Long, preview: String,
        attachments: List<AttachmentInfo>, threadKey: String?, replyTo: List<String>, headers: Map<String, String>,
        inlineParts: List<AttachmentInfo>, inReplyTo: String?, references: List<String>,
    )

    @Query("UPDATE mail_bodies SET subject = :subject, sender = :sender, text = :text, html = :html WHERE mailId = :id")
    suspend fun updateBody(id: Long, subject: String, sender: String, text: String, html: String?)

    @Query("UPDATE mails SET complete = 0 WHERE id = :id")
    suspend fun setIncomplete(id: Long)

    @Query("UPDATE mails SET complete = 1 WHERE id = :id")
    suspend fun setComplete(id: Long)

    @Query("SELECT id FROM mails WHERE accountId = :accountId")
    suspend fun idsOfAccount(accountId: String): List<Long>

    @Query("SELECT * FROM mail_bodies WHERE mailId = :id")
    suspend fun bodyOf(id: Long): MailBodyEntity?

    @Query(
        "SELECT substr(text, 1, :limit + 1) AS text, length(text) AS textLength, CASE WHEN length(html) <= :limit THEN html END AS html, " +
            "COALESCE(length(html), 0) AS htmlLength, " +
            "CASE WHEN COALESCE(length(text), 0) = 0 THEN substr(html, 1, :limit * 2) END AS htmlStart FROM mail_bodies WHERE mailId = :id",
    )
    suspend fun quoteBody(id: Long, limit: Int): QuoteBody?

    @Query("SELECT * FROM mails WHERE folderId = :folderId AND remoteId IS NULL AND messageId = :messageId AND receivedAt = :receivedAt")
    suspend fun reloadCandidates(folderId: Long, messageId: String, receivedAt: Long): List<MailEntity>

    @Query("SELECT * FROM mails WHERE id = :id")
    suspend fun byId(id: Long): MailEntity?

    @Query("SELECT * FROM mails WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<MailEntity>

    @Insert suspend fun insertMail(mail: MailEntity): Long

    @Insert suspend fun insertBody(body: MailBodyEntity)

    @Query("UPDATE mails SET remoteId = :remoteId, read = :read, starred = :starred WHERE id = :id")
    suspend fun reattach(id: Long, remoteId: String, read: Boolean, starred: Boolean)

    @Query("UPDATE mails SET read = :read, starred = :starred WHERE id = :id")
    suspend fun setFlags(id: Long, read: Boolean, starred: Boolean)

    /** The copies of a Gmail mail in other labels carry the same flags. */
    @Query("UPDATE mails SET read = :read, starred = :starred WHERE accountId = :accountId AND gmailId = :gmailId AND (read <> :read OR starred <> :starred)")
    suspend fun setFlagsOfCopies(accountId: String, gmailId: String, read: Boolean, starred: Boolean)

    @Query("SELECT * FROM mails WHERE folderId = :folderId AND remoteId IS NOT NULL AND CAST(remoteId AS INTEGER) BETWEEN :fromUid AND :toUid")
    suspend fun inRange(folderId: Long, fromUid: Long, toUid: Long): List<MailEntity>

    @Query("UPDATE mails SET remoteId = NULL WHERE id = :id")
    suspend fun detach(id: Long)

    @Query("UPDATE mails SET remoteId = NULL WHERE folderId = :folderId")
    suspend fun detachAll(folderId: Long)

    @Query("SELECT MIN(CAST(remoteId AS INTEGER)) FROM mails WHERE folderId = :folderId AND remoteId IS NOT NULL AND CAST(remoteId AS INTEGER) > 0")
    suspend fun lowestUid(folderId: Long): Long?

    @Query("SELECT COUNT(*) FROM mails WHERE folderId = :folderId AND remoteId IS NULL")
    suspend fun detachedCount(folderId: Long): Int

    @Query("SELECT * FROM mails WHERE folderId = :folderId AND remoteId IS NULL")
    suspend fun detached(folderId: Long): List<MailEntity>

    @Query("DELETE FROM mails WHERE id = :id")
    suspend fun delete(id: Long)

    /** Every mail row of the folder, loaded or not as far as the device knows. */
    @Query("SELECT id FROM mails WHERE folderId = :folderId")
    suspend fun idsInFolder(folderId: Long): List<Long>

    /** After the server has emptied the folder. */
    @Query("DELETE FROM mails WHERE folderId = :folderId")
    suspend fun deleteInFolder(folderId: Long)

    /** Inbox mails nobody has checked yet, newest first; mails waiting for a move or delete are left out. */
    @Query(
        "SELECT m.* FROM mails m JOIN folders f ON f.id = m.folderId WHERE m.accountId = :accountId AND f.role = 'INBOX' " +
            "AND m.scamLevel IS NULL AND " + VISIBLE_M + " ORDER BY m.receivedAt DESC, m.id DESC LIMIT :limit",
    )
    suspend fun unchecked(accountId: String, limit: Int): List<MailEntity>

    @Query("UPDATE mails SET scamLevel = :level, scamReasons = :reasons WHERE id = :id")
    suspend fun setScam(id: Long, level: String?, reasons: String)

    /** The senders (lower case, trimmed) of the mails outside spam, trash, sent and drafts that were not flagged, with their counts. */
    @Query(
        "SELECT lower(trim(m.fromAddress)) AS address, COUNT(*) AS mails FROM mails m JOIN folders f ON f.id = m.folderId " +
            "WHERE f.role NOT IN ('SPAM', 'TRASH', 'SENT', 'DRAFTS') AND trim(m.fromAddress) <> '' AND m.receivedAt < :before " +
            "AND (m.scamLevel IS NULL OR m.scamLevel NOT IN ('caution', 'warning')) AND " + VISIBLE_M + " GROUP BY address",
    )
    suspend fun senderCounts(before: Long): List<SenderCount>

    /** The mails the user sent: their recipients, and the sender (one of the user's own addresses). */
    @Query("SELECT m.recipients AS recipients, m.fromAddress AS sender FROM mails m JOIN folders f ON f.id = m.folderId WHERE f.role = 'SENT'")
    suspend fun sentMails(): List<SentRow>

    @Query("SELECT m.id FROM mails m JOIN folders f ON f.id = m.folderId WHERE f.role = 'INBOX' AND lower(trim(m.fromAddress)) = :address AND " + VISIBLE_M)
    suspend fun inboxIdsOf(address: String): List<Long>

    @Query("UPDATE mails SET scamLevel = NULL, scamReasons = '[]' WHERE lower(trim(fromAddress)) = :address")
    suspend fun resetScam(address: String)

    /**
     * The senders of mails outside spam, trash, sent and drafts that were not flagged, whose address or name matches [like]
     * (a LIKE pattern with `\` as escape). The name is the one of the newest mail.
     */
    @Query(
        "SELECT lower(trim(m.fromAddress)) AS address, m.fromName AS name, COUNT(*) AS mails, MAX(m.receivedAt) AS lastAt " +
            "FROM mails m JOIN folders f ON f.id = m.folderId WHERE f.role NOT IN ('SPAM', 'TRASH', 'SENT', 'DRAFTS') AND trim(m.fromAddress) <> '' " +
            "AND (m.fromAddress LIKE :like ESCAPE '\\' OR m.fromName LIKE :like ESCAPE '\\') " +
            "AND (m.scamLevel IS NULL OR m.scamLevel NOT IN ('caution', 'warning')) AND " + VISIBLE_M + " GROUP BY address",
    )
    suspend fun suggestSenders(like: String): List<SuggestSender>

    /** The addresses the user's sent mails came from. */
    @Query("SELECT DISTINCT lower(trim(m.fromAddress)) FROM mails m JOIN folders f ON f.id = m.folderId WHERE f.role = 'SENT'")
    suspend fun sentSenders(): List<String>

    /** Sent mails whose recipients match one of the LIKE patterns bound in [query] (built by `RecipientSuggestions`). */
    @RawQuery
    suspend fun sentTo(query: SupportSQLiteQuery): List<SentHit>
}

data class SuggestSender(val address: String, val name: String, val mails: Int, val lastAt: Long) {
    override fun toString() = "SuggestSender(redacted)"
}

data class SentHit(val recipients: String, val at: Long) {
    override fun toString() = "SentHit(redacted)"
}

data class SenderCount(val address: String, val mails: Int) {
    override fun toString() = "SenderCount(redacted)"
}

data class SentRow(val recipients: String, val sender: String) {
    override fun toString() = "SentRow(redacted)"
}

/**
 * The lists and neighbours for the sorts other than newest first, as SQL text. Only numbers, role names and a quoted account id
 * go into the text; the list of newest first keeps its fixed queries, which the index serves.
 */
internal object MailSortSql {
    /** Takes off up to four of "Re:", "Fwd:", "AW:" and "WG:" in any case, one after the other. */
    private fun strip(e: String) =
        "ltrim(substr($e, CASE WHEN lower(substr($e, 1, 3)) IN ('re:', 'aw:', 'wg:') THEN 4 WHEN lower(substr($e, 1, 4)) = 'fwd:' THEN 5 ELSE 1 END))"

    private val SUBJECT_KEY = "lower(" + (1..4).fold("m.subject") { e, _ -> strip(e) } + ")"
    private const val SENDER_KEY = "lower(COALESCE(NULLIF(trim(m.fromName), ''), m.fromAddress))"

    private fun key(sort: MailSort) = when (sort) {
        MailSort.DATE_DESC, MailSort.DATE_ASC -> "m.receivedAt"
        MailSort.SENDER_ASC, MailSort.SENDER_DESC -> SENDER_KEY
        MailSort.SUBJECT_ASC, MailSort.SUBJECT_DESC -> SUBJECT_KEY
    }

    private fun descending(sort: MailSort) = sort == MailSort.DATE_DESC || sort == MailSort.SENDER_DESC || sort == MailSort.SUBJECT_DESC

    private fun quoted(text: String?) = if (text == null) "NULL" else "'" + text.replace("'", "''") + "'"

    private fun where(scope: MailScope, filter: Int, hideStarred: Int): String = when (scope) {
        is MailScope.Folder -> "WHERE m.folderId = ${scope.id} AND " + VISIBLE_M + FILTER + HIDE
        is MailScope.AllOf -> ROLE_WHERE.replace(":role", quoted(scope.role.name))
        is MailScope.Starred -> "WHERE (:accountId IS NULL OR m.accountId = :accountId) AND " + STARRED_ONCE + FILTER
    }.replace(":accountId", quoted((scope as? MailScope.Starred)?.accountId))
        .replace(":filter", filter.toString()).replace(":hideStarred", hideStarred.toString())

    fun list(scope: MailScope, filter: Int, hideStarred: Int, sort: MailSort): SupportSQLiteQuery {
        val dir = if (descending(sort)) "DESC" else "ASC"
        return SimpleSQLiteQuery(SELECT_ROW + where(scope, filter, hideStarred) + " ORDER BY ${key(sort)} $dir, m.id $dir")
    }

    /** The mail below [id] in the list [list] builds ([older]), else the one above it. */
    fun neighbour(id: Long, older: Boolean, scope: MailScope, filter: Int, hideStarred: Int, sort: MailSort): SupportSQLiteQuery {
        val key = key(sort)
        val smaller = descending(sort) == older
        val op = if (smaller) "<" else ">"
        val dir = if (smaller) "DESC" else "ASC"
        val here = "(SELECT $key FROM mails m WHERE m.id = $id)"
        val after = " AND ($key $op $here OR ($key = $here AND m.id $op $id))"
        return SimpleSQLiteQuery(NEIGHBOUR_SELECT + where(scope, filter, hideStarred) + after + " ORDER BY $key $dir, m.id $dir LIMIT 1")
    }
}
