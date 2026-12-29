package com.prudii.mail.mail.graph

import android.annotation.SuppressLint
import android.content.Context
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.imap.htmlToText
import com.prudii.mail.mail.imap.parseHeaderFields
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.prudii.mail.mail.send.ComposedFile
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import com.prudii.mail.mail.SinkException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Base64
import java.io.OutputStream
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import okio.BufferedSink

/** One page of changes. The links are secrets of sorts: they stay out of [toString]. */
data class DeltaPage(
    val changedIds: List<String>,
    val removedIds: List<String>,
    val nextLink: String?,
    val deltaLink: String?,
) {
    override fun toString() = "DeltaPage(changed=${changedIds.size}, removed=${removedIds.size})"
}

/** Messages of these exceptions never hold URLs or tokens. */
sealed class GraphException(message: String) : IOException(message)

/** HTTP 401: the token was refused. */
class GraphLoginException : GraphException("graph login refused")

/** The delta link is too old: start again. */
class DeltaExpiredException : GraphException("graph delta expired")

/** HTTP 429, 503 or 504. */
class GraphBusyException(val retryAfterSeconds: Long?) : GraphException("graph busy")

class GraphUnavailableException(
    val trouble: ConnectionTrouble,
    /** There was a connection: this is not just a phone without a network. */
    val reached: Boolean = false,
) : GraphException("graph unavailable: $trouble")

/** HTTP 404. */
class GraphGoneException : GraphException("graph item gone")

/**
 * Any other 4xx. [graphCode] is Graph's own error.code (a short word such as ErrorInvalidIdMalformed, kept only if it is
 * plain letters, digits and underscores); [call] names the request that was refused where that is not the main one.
 * Neither carries a mail, an address, a token or a link.
 */
class GraphRefusedException(val code: Int = 400, val graphCode: String? = null, val call: String? = null) : GraphException("graph refused")

/** The answer of a request that must not be repeated: only the status counts. */
class GraphStatusException(val code: Int, val retryAfterSeconds: Long?) : GraphException("graph status $code")

interface GraphClient {
    /** [deltaLink] may also be a next link; null starts a new round. */
    suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage
}

private const val MAX_BODY = 1L shl 20
private const val PAGE_BODY = 16L shl 20
private const val SMALL_PAGE_BODY = 32L shl 20
private const val PAGE_SIZE = 25
private const val BATCH_SIZE = 20
private const val MAX_FOLDERS = 5000
private const val EMPTY_PAGE = 100
private const val MAX_EMPTY_ROUNDS = 2000
private const val GRAPH_BASE = "https://graph.microsoft.com"
private const val IMMUTABLE = "IdType=\"ImmutableId\""

/** contentId exists on microsoft.graph.fileAttachment only; on the attachment collection it needs the type cast. */
private const val FILE_CONTENT_ID = "microsoft.graph.fileAttachment/contentId"
private const val MAIL_SELECT =
    "subject,from,toRecipients,ccRecipients,receivedDateTime,isRead,flag,hasAttachments,internetMessageId,body,parentFolderId," +
        "conversationId,replyTo,internetMessageHeaders"
private const val FOLDER_SELECT = "id,displayName,parentFolderId,totalItemCount,unreadItemCount,childFolderCount"
private val JSON_TYPE = "application/json".toMediaType()
private val TEXT_TYPE = "text/plain".toMediaType()
private val BYTES_TYPE = "application/octet-stream".toMediaType()

/** Below this a file goes into one request; above, over an upload session. */
private const val DIRECT_LIMIT = 3_000_000L

/** A multiple of 320 KiB (12 times) and below the 4 MB Microsoft recommends. */
private const val CHUNK = 12 * 327_680


/** Counts what one call puts on a connection. */
private class Exchanges(val once: Boolean) { val n = java.util.concurrent.atomic.AtomicInteger() }
private class Reply(val code: Int, val retryAfter: Long?, val body: String, val tooBig: Boolean)
private class Part(val status: Int, val retryAfter: Long?, val body: JSONObject?)

class OkHttpGraphClient internal constructor(
    private val clock: () -> Long,
    baseUrl: String,
    /** Upload sessions must be https. Only the tests of this module switch it off. */
    private val uploadHttpsOnly: Boolean,
    configure: OkHttpClient.Builder.() -> Unit,
) : GraphClient, GraphMailClient {
    constructor(clock: () -> Long) : this(clock, GRAPH_BASE, true, {})

    /** Another host; for the local test variant only. */
    constructor(clock: () -> Long, baseUrl: String) : this(clock, baseUrl, false, {})

    internal constructor(clock: () -> Long, baseUrl: String, configure: OkHttpClient.Builder.() -> Unit) :
        this(clock, baseUrl, false, configure)

    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .apply(configure)
        // OkHttp also asks again on its own after 408 or 503 with Retry-After; a second exchange of a "once" call is never made.
        .addNetworkInterceptor { chain ->
            val count = chain.request().tag(Exchanges::class.java)
            if (count != null && count.n.incrementAndGet() > 1 && count.once) throw IOException("second exchange")
            chain.proceed(chain.request())
        }
        .build()

    /** For a request that must never be repeated: no silent retry after a connection failure. */
    private val once = http.newBuilder()
        .retryOnConnectionFailure(false)
        .build()

    private fun String.toHttpUrl(): HttpUrl = toHttpUrlOrNull() ?: throw GraphUnavailableException(ConnectionTrouble.SERVER)

    private fun isGraph(url: HttpUrl) =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port

    /** A malformed answer is no answer; the exception never carries a value of it. */
    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (_: JSONException) {
        throw GraphUnavailableException(ConnectionTrouble.SERVER)
    }

    private fun minimal() = "$IMMUTABLE, return=minimal"

    private fun prefer(pageSize: Int?) = if (pageSize == null) IMMUTABLE else "$IMMUTABLE, odata.maxpagesize=$pageSize"

    private fun seconds(millis: Long) = Instant.ofEpochSecond(millis / 1000).toString()

    /** An id as one encoded path segment, for the relative urls of a batch. */
    private fun segment(id: String) = base.newBuilder().encodedPath("/").addPathSegment(id).build().encodedPath.removePrefix("/")

    private fun v1(vararg segments: String) =
        base.newBuilder().encodedPath("/").addPathSegments("v1.0").apply { segments.forEach(::addPathSegments) }

    private fun messageUrl(id: String, tail: String? = null) =
        base.newBuilder().encodedPath("/").addPathSegments("v1.0/me/messages").addPathSegment(id)
            .apply { if (tail != null) addPathSegments(tail) }.build()

    override suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage = guard {
        val url = if (deltaLink == null) {
            base.newBuilder()
                .addEncodedPathSegments("v1.0/me/mailFolders/inbox/messages/delta")
                .addQueryParameter("changeType", "created")
                .addQueryParameter("\$select", "id")
                .addQueryParameter("\$filter", "receivedDateTime ge ${seconds(clock())}")
                .build()
        } else {
            deltaLink.toHttpUrl()
        }
        // Larger pages: a long backlog must fit into the time of one run.
        val reply = send(token, url, "GET", null, "odata.maxpagesize=100", MAX_BODY)
        val json = try {
            json(reply)
        } catch (_: GraphGoneException) {
            throw GraphUnavailableException(ConnectionTrouble.SERVER)
        } catch (_: GraphRefusedException) {
            throw GraphUnavailableException(ConnectionTrouble.SERVER)
        }
        return parseDelta(json)
    }

    // ---- folders ----

    override suspend fun folders(token: String): List<GraphFolder> = guard {
        val result = mutableListOf<GraphFolder>()
        suspend fun list(first: HttpUrl, depth: Int) {
            val found = mutableListOf<JSONObject>()
            var url: HttpUrl? = first
            while (url != null) {
                val json = json(send(token, url, "GET", null, prefer(null), MAX_BODY))
                val items = json.optJSONArray("value")
                if (items != null) for (i in 0 until items.length()) found += items.getJSONObject(i)
                url = json.text("@odata.nextLink").ifEmpty { null }?.toHttpUrl()
            }
            val children = mutableListOf<String>()
            for (item in found) {
                // Search folders hold no mails of their own. Their root ("Search Folders") has no marker of its own; the syncer hides it.
                if (item.optString("@odata.type").endsWith("mailSearchFolder")) continue
                val id = item.getString("id")
                result += GraphFolder(
                    id = id,
                    name = item.text("displayName"),
                    parentId = item.text("parentFolderId").ifEmpty { null },
                    total = item.optInt("totalItemCount"),
                    unread = item.optInt("unreadItemCount"),
                )
                if (item.optInt("childFolderCount") > 0) children += id
            }
            if (result.size > MAX_FOLDERS || depth > 16) throw GraphUnavailableException(ConnectionTrouble.SERVER)
            for (id in children) {
                list(v1("me/mailFolders").addPathSegment(id).addPathSegments("childFolders").folderQuery(), depth + 1)
            }
        }
        list(v1("me/mailFolders").folderQuery(), 0)
        return result
    }

    private fun HttpUrl.Builder.folderQuery() = addQueryParameter("\$top", "100").addQueryParameter("\$select", FOLDER_SELECT).build()

    override suspend fun wellKnown(token: String, names: List<String>): Map<String, String> = guard {
        val result = linkedMapOf<String, String>()
        for (name in names) {
            val url = v1("me/mailFolders").addPathSegment(name).addQueryParameter("\$select", "id").build()
            try {
                result[name] = json(send(token, url, "GET", null, prefer(null), MAX_BODY)).getString("id")
            } catch (_: GraphGoneException) {
                // This folder does not exist for the account.
            }
        }
        return result
    }

    // ---- mails ----

    override suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage {
        val url = if (link == null) {
            v1("me/mailFolders").addPathSegment(folderId).addPathSegments("messages/delta")
                .addQueryParameter("\$select", MAIL_SELECT)
                .addQueryParameter("\$filter", "receivedDateTime ge ${seconds(sinceMillis)}")
                .addQueryParameter("\$orderby", "receivedDateTime desc")
                .build()
        } else {
            link.toHttpUrl()
        }
        return page(token, url, PAGE_SIZE, folderId)
    }

    override suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage {
        val url = if (link == null) {
            v1("me/mailFolders").addPathSegment(folderId).addPathSegments("messages")
                .addQueryParameter("\$select", MAIL_SELECT)
                .addQueryParameter("\$filter", "receivedDateTime le ${seconds(beforeMillis)}")
                .addQueryParameter("\$orderby", "receivedDateTime desc")
                .addQueryParameter("\$top", count.toString())
                .build()
        } else {
            link.toHttpUrl()
        }
        return page(token, url, null, folderId)
    }

    /** A page of 25 mails; too big for 16 MiB, the same link is asked again for a single mail. */
    private suspend fun page(token: String, url: HttpUrl, size: Int?, folderId: String): MailPage = guard {
        var reply = send(token, url, "GET", null, prefer(size), PAGE_BODY)
        if (reply.tooBig && reply.code == 200) {
            val small = if (url.queryParameter("\$top") != null) url.newBuilder().setQueryParameter("\$top", "1").build() else url
            reply = send(token, small, "GET", null, prefer(1), SMALL_PAGE_BODY)
        }
        val json = json(reply)
        val mails = mutableListOf<NewMail>()
        val parents = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val withFiles = mutableListOf<Int>()
        val items = json.optJSONArray("value")
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                if (item.has("@removed")) {
                    removed += item.getString("id")
                    continue
                }
                val mail = parseMail(item)
                // A picture of the text can be there although hasAttachments says no.
                if (item.optBoolean("hasAttachments") || hasPictures(mail.html)) withFiles += mails.size
                mails += mail
                parents += item.text("parentFolderId").ifEmpty { folderId }
            }
        }
        if (withFiles.isNotEmpty()) {
            val found = attachments(token, withFiles.map { mails[it].remoteId })
            withFiles.forEachIndexed { n, at ->
                mails[at] = mails[at].copy(attachments = found[n].files, inlineParts = found[n].inline, partsMissing = found[n].missing)
            }
        }
        return MailPage(
            mails = mails.indices.map { GraphMail(parents[it], mails[it]) },
            removedIds = removed,
            nextLink = json.text("@odata.nextLink").ifEmpty { null },
            deltaLink = json.text("@odata.deltaLink").ifEmpty { null },
        )
    }

    private fun parseMail(item: JSONObject): NewMail {
        val from = item.optJSONObject("from")?.optJSONObject("emailAddress")
        val body = item.optJSONObject("body")
        val content = body?.text("content").orEmpty()
        val html = if (body?.text("contentType").equals("html", ignoreCase = true)) content else null
        val recipients = listOf("toRecipients", "ccRecipients").flatMap { key ->
            val list = item.optJSONArray(key)
            if (list == null) {
                emptyList()
            } else {
                (0 until list.length()).mapNotNull {
                    list.optJSONObject(it)?.optJSONObject("emailAddress")?.text("address")?.takeIf { a -> a.isNotEmpty() }
                }
            }
        }
        val fields = parseHeaderFields(headerBlock(item.optJSONArray("internetMessageHeaders")))
        val replyTo = item.optJSONArray("replyTo")?.let { list ->
            (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optJSONObject("emailAddress")?.text("address")?.takeIf(String::isNotEmpty) }
        }.orEmpty()
        val partial = listOf("subject", "body", "from", "receivedDateTime").none { item.has(it) }
        return NewMail(
            remoteId = item.getString("id"),
            messageId = item.text("internetMessageId").ifBlank { null },
            gmailId = null,
            subject = item.text("subject"),
            fromName = from?.text("name").orEmpty(),
            fromAddress = from?.text("address").orEmpty(),
            recipients = recipients.joinToString(", "),
            receivedAt = try {
                Instant.parse(item.text("receivedDateTime")).toEpochMilli()
            } catch (_: DateTimeParseException) {
                0L
            },
            flags = flagsOf(item),
            attachments = emptyList(),
            text = if (html != null) htmlToText(html) else content,
            html = html,
            partial = partial,
            hasRead = !partial || item.has("isRead"),
            hasStar = !partial || item.has("flag"),
            inReplyTo = fields.inReplyTo,
            references = fields.references,
            serverThreadId = item.text("conversationId").ifBlank { null },
            replyTo = replyTo.ifEmpty { fields.replyTo },
            headers = fields.headers,
        )
    }

    private fun flagsOf(item: JSONObject) = MailFlags(
        read = item.optBoolean("isRead"),
        starred = item.optJSONObject("flag")?.text("flagStatus") == "flagged",
    )

    /** Parts of one mail: files, inline pictures, and whether the list is known to be incomplete (see [attachments]). */
    private class PartList(val files: List<AttachmentInfo>, val inline: List<AttachmentInfo>, val missing: Boolean)

    /**
     * Attachments and inline pictures, one entry per id. A part marked inline is inline, also when no cid: of the HTML
     * points to it: the text may name it by file name or not at all. Every other part is an attachment.
     *
     * contentId belongs to microsoft.graph.fileAttachment, not to the base type attachment that the collection is typed
     * as; a plain `$select=contentId` there is answered with 400, so it is asked with the type cast. If a mail's list is
     * refused anyway it is asked again without contentId. A mail whose list could not be had at all, or only without
     * contentId while it has inline parts, is flagged [PartList.missing]: the store keeps it incomplete and the reader
     * asks again when the mail is opened.
     */
    private suspend fun attachments(
        token: String, ids: List<String>,
    ): List<PartList> = guard {
        val select = "id,name,size,isInline,contentType,$FILE_CONTENT_ID"
        val plain = "id,name,size,isInline,contentType"
        fun urls(ids: List<String>, fields: String) = ids.map { "/me/messages/${segment(it)}/attachments?\$select=$fields" }
        val parts = batch(token, urls(ids, select)).toMutableList()
        val refused = parts.indices.filter { failure(parts[it].status, parts[it].retryAfter, parts[it].body) is GraphRefusedException }
        if (refused.isNotEmpty()) {
            val again = batch(token, urls(refused.map { ids[it] }, plain))
            refused.forEachIndexed { n, at -> parts[at] = again[n] }
        }
        return parts.mapIndexed { at, part ->
            // One mail whose parts cannot be listed must not stop the fetch of the folder: it is marked and asked again later.
            failure(part.status, part.retryAfter, part.body, "attachments")?.let {
                if (it is GraphGoneException || it is GraphRefusedException) return@mapIndexed PartList(emptyList(), emptyList(), true) else throw it
            }
            val list = part.body?.optJSONArray("value") ?: return@mapIndexed PartList(emptyList(), emptyList(), true)
            val files = mutableListOf<AttachmentInfo>()
            val inline = mutableListOf<AttachmentInfo>()
            for (item in (0 until list.length()).map { list.getJSONObject(it) }) {
                val contentId = item.text("contentId").trim().removePrefix("<").removeSuffix(">").ifEmpty { null }
                val info = AttachmentInfo(
                    item.text("name"), item.optLong("size"), part = item.text("id").ifEmpty { null },
                    mime = item.text("contentType").ifBlank { "application/octet-stream" }, contentId = contentId,
                )
                if (item.optBoolean("isInline")) {
                    // Marked inline, shown by cid: or not: the reader looks for the picture among all parts.
                    inline += info
                } else {
                    files += info
                }
            }
            PartList(files, inline, missing = at in refused && inline.isNotEmpty())
        }
    }

    override suspend fun places(token: String, ids: List<String>): Map<String, MailPlace?> = guard {
        val parts = batch(token, ids.map { "/me/messages/${segment(it)}?\$select=parentFolderId,isRead,flag" })
        val result = linkedMapOf<String, MailPlace?>()
        ids.forEachIndexed { i, id ->
            val part = parts[i]
            val trouble = failure(part.status, part.retryAfter, part.body)
            result[id] = when {
                trouble is GraphGoneException -> null
                trouble != null -> throw trouble
                else -> {
                    val body = part.body ?: throw GraphUnavailableException(ConnectionTrouble.SERVER)
                    MailPlace(body.text("parentFolderId"), flagsOf(body))
                }
            }
        }
        return result
    }

    /** Parts in the order of [urls]; asks in groups of 20, each part wanting immutable ids too. */
    private suspend fun batch(token: String, urls: List<String>, method: String = "GET"): List<Part> = guard {
        val result = mutableListOf<Part>()
        for (group in urls.chunked(BATCH_SIZE)) {
            val requests = JSONArray()
            group.forEachIndexed { i, url ->
                requests.put(
                    JSONObject().put("id", i.toString()).put("method", method).put("url", url)
                        .put("headers", JSONObject().put("Prefer", IMMUTABLE)),
                )
            }
            val body = JSONObject().put("requests", requests).toString()
            val json = json(send(token, v1("\$batch").build(), "POST", body, prefer(null), MAX_BODY))
            val answers = json.optJSONArray("responses") ?: throw GraphUnavailableException(ConnectionTrouble.SERVER)
            val byId = HashMap<String, Part>()
            for (i in 0 until answers.length()) {
                val a = answers.getJSONObject(i)
                val headers = a.optJSONObject("headers")
                val retry = headers?.keys()?.asSequence()?.firstOrNull { it.equals("Retry-After", ignoreCase = true) }
                    ?.let { headers.optString(it).trim().toLongOrNull() }
                byId[a.optString("id")] = Part(a.optInt("status"), retry, a.optJSONObject("body"))
            }
            group.indices.forEach { result += byId[it.toString()] ?: throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        }
        return result
    }

    // ---- changes ----

    override suspend fun setRead(token: String, id: String, read: Boolean) {
        check(send(token, messageUrl(id), "PATCH", JSONObject().put("isRead", read).toString(), minimal(), MAX_BODY), ignoreSize = true)
    }

    override suspend fun setStarred(token: String, id: String, starred: Boolean) {
        val flag = JSONObject().put("flagStatus", if (starred) "flagged" else "notFlagged")
        check(send(token, messageUrl(id), "PATCH", JSONObject().put("flag", flag).toString(), minimal(), MAX_BODY), ignoreSize = true)
    }

    override suspend fun move(token: String, id: String, folderId: String): String {
        val body = JSONObject().put("destinationId", folderId).toString()
        return guard { json(send(token, messageUrl(id, "move"), "POST", body, prefer(null), MAX_BODY)).getString("id") }
    }

    override suspend fun delete(token: String, id: String) {
        check(send(token, messageUrl(id), "DELETE", null, prefer(null), MAX_BODY), ignoreSize = true)
    }

    /** Lists a hundred ids at a time and deletes them in batches, until the folder has none; a mail already gone counts as deleted. */
    override suspend fun emptyFolder(token: String, folderId: String): Int = guard {
        var gone = 0
        repeat(MAX_EMPTY_ROUNDS) {
            val url = v1("me/mailFolders").addPathSegment(folderId).addPathSegments("messages")
                .addQueryParameter("\$select", "id").addQueryParameter("\$top", EMPTY_PAGE.toString()).build()
            val items = json(send(token, url, "GET", null, prefer(null), PAGE_BODY)).optJSONArray("value")
            val ids = if (items == null) emptyList() else (0 until items.length()).map { items.getJSONObject(it).getString("id") }
            if (ids.isEmpty()) return@guard gone
            for (part in batch(token, ids.map { "/me/messages/${segment(it)}" }, "DELETE")) {
                val trouble = failure(part.status, part.retryAfter, part.body)
                if (trouble != null && trouble !is GraphGoneException) throw trouble
                gone++
            }
        }
        gone
    }

    /** Pictures in the text: they may be inline attachments, which hasAttachments does not count. */
    private fun hasPictures(html: String?): Boolean = html != null && (html.contains("cid:", ignoreCase = true) || html.contains("<img", ignoreCase = true))

    override suspend fun message(token: String, id: String): NewMail? = guard {
        val url = messageUrl(id).newBuilder().addQueryParameter("\$select", MAIL_SELECT).build()
        val item = try {
            json(send(token, url, "GET", null, prefer(null), PAGE_BODY))
        } catch (_: GraphGoneException) {
            return null
        }
        val mail = parseMail(item)
        if (!item.optBoolean("hasAttachments") && !hasPictures(mail.html)) return mail
        val found = attachments(token, listOf(mail.remoteId)).single()
        mail.copy(attachments = found.files, inlineParts = found.inline, partsMissing = found.missing)
    }

    override suspend fun attachment(token: String, messageId: String, attachmentId: String, out: OutputStream) {
        val url = base.newBuilder().encodedPath("/").addPathSegments("v1.0/me/messages").addPathSegment(messageId)
            .addPathSegment("attachments").addPathSegment(attachmentId).addPathSegment("\$value").build()
        if (!isGraph(url)) throw GraphUnavailableException(ConnectionTrouble.SERVER)
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Prefer", IMMUTABLE).get().build()
        val call = http.newCall(request)
        coroutineScope {
            val work = async(Dispatchers.IO) {
                try {
                    call.execute().use { response ->
                        failure(response.code, response.header("Retry-After")?.trim()?.toLongOrNull(), null as String?)?.let { throw it }
                        response.body.byteStream().use { it.copyTo(out) }
                    }
                } catch (e: IOException) {
                    if (e is GraphException || e is SinkException) throw e
                    if (call.isCanceled()) throw CancellationException("cancelled")
                    throw GraphUnavailableException(e.trouble())
                }
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            }
        }
    }

    // ---- sending ----

    override suspend fun createDraft(token: String, mime: File): String = guard {
        val body = object : RequestBody() {
            override fun contentType() = TEXT_TYPE
            override fun contentLength() = (mime.length() + 2) / 3 * 4
            override fun writeTo(sink: BufferedSink) {
                Base64.getEncoder().wrap(sink.outputStream()).use { out -> mime.inputStream().use { it.copyTo(out) } }
            }
        }
        val reply = send(token, v1("me/messages").build(), "POST", null, prefer(null), MAX_BODY, body = body, repeat = false)
        json(reply).getString("id")
    }

    /** Not repeated by OkHttp: a lost answer would put the file into the mail twice. The caller starts over with a new draft. */
    override suspend fun addFile(token: String, draftId: String, file: ComposedFile) {
        val size = file.file.length()
        if (size < DIRECT_LIMIT) {
            val item = JSONObject().put("@odata.type", "#microsoft.graph.fileAttachment").put("name", file.name)
                .put("contentType", file.mime).put("contentBytes", Base64.getEncoder().encodeToString(file.file.readBytes()))
            if (file.contentId != null) item.put("isInline", true).put("contentId", file.contentId)
            check(send(token, messageUrl(draftId, "attachments"), "POST", item.toString(), minimal(), MAX_BODY, repeat = false), ignoreSize = true)
            return
        }
        val item = JSONObject().put("attachmentType", "file").put("name", file.name).put("size", size).put("contentType", file.mime)
        if (file.contentId != null) item.put("isInline", true).put("contentId", file.contentId)
        val answer = guard {
            json(
                send(token, messageUrl(draftId, "attachments/createUploadSession"), "POST", JSONObject().put("AttachmentItem", item).toString(), prefer(null), MAX_BODY),
            )
        }
        // The address is a secret of its own; it only goes into requests, never into a message.
        val url = (answer.text("uploadUrl").toHttpUrlOrNull() ?: throw GraphUnavailableException(ConnectionTrouble.SERVER))
        var start = 0L
        while (start < size) {
            val end = minOf(start + CHUNK, size)
            val part = start
            val body = object : RequestBody() {
                override fun contentType() = BYTES_TYPE
                override fun contentLength() = end - part
                override fun writeTo(sink: BufferedSink) {
                    RandomAccessFile(file.file, "r").use { raf ->
                        raf.seek(part)
                        val buffer = ByteArray(64 * 1024)
                        var left = end - part
                        while (left > 0) {
                            val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("file shorter than announced")
                            sink.write(buffer, 0, n)
                            left -= n
                        }
                    }
                }
            }
            check(send(null, url, "PUT", null, null, MAX_BODY, body = body, repeat = false, range = "bytes $start-${end - 1}/$size"), ignoreSize = true)
            start = end
        }
    }

    override suspend fun sendDraft(token: String, draftId: String) {
        val reply = send(token, messageUrl(draftId, "send"), "POST", "", null, MAX_BODY, repeat = false)
        when (reply.code) {
            202 -> return
            // Nothing was sent: the caller may renew the token and ask again.
            401 -> throw GraphLoginException()
            else -> throw GraphStatusException(reply.code, reply.retryAfter)
        }
    }

    override suspend fun draftState(token: String, id: String): DraftState? = guard {
        val url = messageUrl(id).newBuilder().addQueryParameter("\$select", "isDraft,parentFolderId").build()
        try {
            stateOf(json(send(token, url, "GET", null, prefer(null), MAX_BODY)))
        } catch (_: GraphGoneException) {
            null
        }
    }

    /** A missing or null isDraft is no answer: it must not read as "sent". */
    private fun stateOf(item: JSONObject) = DraftState(item.getBoolean("isDraft"), item.text("parentFolderId"))

    override suspend fun idsByMessageId(token: String, messageId: String): List<Pair<String, DraftState>> = guard {
        val url = v1("me/messages")
            .addQueryParameter("\$filter", "internetMessageId eq '${messageId.replace("'", "''")}'")
            .addQueryParameter("\$select", "id,isDraft,parentFolderId").addQueryParameter("\$top", "20").build()
        val items = json(send(token, url, "GET", null, prefer(null), MAX_BODY)).optJSONArray("value") ?: return emptyList()
        (0 until items.length()).map { items.getJSONObject(it).let { item -> item.getString("id") to stateOf(item) } }
    }

    override suspend fun idsByOwnHeader(token: String, value: String): List<String> = guard {
        val url = v1("me/mailFolders/sentitems/messages")
            .addQueryParameter("\$select", "id,internetMessageHeaders").addQueryParameter("\$orderby", "sentDateTime desc")
            .addQueryParameter("\$top", "50").build()
        val items = json(send(token, url, "GET", null, prefer(null), PAGE_BODY)).optJSONArray("value") ?: return emptyList()
        val found = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val headers = item.optJSONArray("internetMessageHeaders") ?: continue
            if ((0 until headers.length()).any { headers.optJSONObject(it)?.text("value")?.trim() == value }) found += item.getString("id")
        }
        found
    }

    // ---- wire ----

    /**
     * [token] null: no Authorization, for the address of an upload session (which has its own secret in it, and which must be
     * https). [repeat] false: OkHttp may not send it a second time.
     */
    private suspend fun send(
        token: String?, url: HttpUrl, method: String, json: String?, prefer: String?, limit: Long,
        body: RequestBody? = null, repeat: Boolean = true, range: String? = null,
    ): Reply {
        if (token != null) {
            // The token must never leave graph.microsoft.com, not even by a link it hands out.
            if (!isGraph(url)) throw GraphUnavailableException(ConnectionTrouble.SERVER)
        } else if (uploadHttpsOnly && url.scheme != "https") {
            throw GraphRefusedException(400)
        }
        val builder = Request.Builder().url(url)
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (prefer != null) builder.header("Prefer", prefer)
        if (range != null) builder.header("Content-Range", range)
        val exchanges = Exchanges(once = !repeat)
        builder.tag(Exchanges::class.java, exchanges)
        val request = builder.method(method, body ?: json?.toRequestBody(JSON_TYPE)).build()
        val call = (if (repeat) http else once).newCall(request)
        return coroutineScope {
            val work = async(Dispatchers.IO) {
                try {
                    call.execute().use { read(it, limit) }
                } catch (e: IOException) {
                    if (e is GraphException) throw e
                    if (call.isCanceled()) throw CancellationException("cancelled")
                    throw GraphUnavailableException(e.trouble(), reached = exchanges.n.get() > 0)
                }
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                // Also aborts a body that is being read right now.
                call.cancel()
                throw e
            }
        }
    }

    private fun read(response: Response, limit: Long): Reply {
        val source = response.body.source()
        source.request(limit + 1)
        val tooBig = source.buffer.size > limit
        val body = if (tooBig) "" else source.buffer.readUtf8()
        return Reply(response.code, response.header("Retry-After")?.trim()?.toLongOrNull(), body, tooBig)
    }

    /** The exception for an answer, null for a success. */
    private fun failure(code: Int, retryAfter: Long?, body: String?, call: String? = null): GraphException? = when {
        code in 200..299 -> null
        code == 401 -> GraphLoginException()
        code in 400..499 && body != null && errorCode(body).equals("syncStateNotFound", ignoreCase = true) -> DeltaExpiredException()
        code == 404 -> GraphGoneException()
        code == 410 -> DeltaExpiredException()
        code == 429 || code == 503 || code == 504 -> GraphBusyException(retryAfter)
        code in 400..499 -> GraphRefusedException(code, body?.let(::errorCode)?.let(::plainWord), call)
        else -> GraphUnavailableException(ConnectionTrouble.SERVER)
    }

    /** Only a plain word may reach the fetch log. */
    private fun plainWord(text: String) = text.takeIf { it.length in 1..48 && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c == '_' } }

    private fun failure(code: Int, retryAfter: Long?, body: JSONObject?, call: String? = null): GraphException? =
        failure(code, retryAfter, body?.toString(), call)

    /** [ignoreSize]: an action whose answer is not used; a success stays one, however big the answer. */
    private fun check(reply: Reply, ignoreSize: Boolean = false) {
        failure(reply.code, reply.retryAfter, reply.body)?.let { throw it }
        if (reply.tooBig && !ignoreSize) throw GraphUnavailableException(ConnectionTrouble.SERVER)
    }

    private fun json(reply: Reply): JSONObject {
        check(reply)
        return try {
            JSONObject(reply.body)
        } catch (_: JSONException) {
            // For example the login page of a wifi.
            throw GraphUnavailableException(ConnectionTrouble.SERVER)
        }
    }

    private fun errorCode(body: String) = try {
        JSONObject(body).optJSONObject("error")?.text("code")
    } catch (_: JSONException) {
        null
    }

    private fun parseDelta(json: JSONObject): DeltaPage {
        val changed = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val items = json.optJSONArray("value")
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val id = item.getString("id")
                if (item.has("@removed")) removed += id else changed += id
            }
        }
        return DeltaPage(
            changed,
            removed,
            json.text("@odata.nextLink").ifEmpty { null },
            json.text("@odata.deltaLink").ifEmpty { null },
        )
    }
}

/** Remembers where the last delta round ended. */
interface GraphStateStore {
    fun load(accountId: String): String?
    fun save(accountId: String, deltaLink: String)
    fun forget(accountId: String)
}

class PrefsGraphStateStore(context: Context) : GraphStateStore {
    private val prefs = context.getSharedPreferences("graph-state", Context.MODE_PRIVATE)

    override fun load(accountId: String): String? = prefs.getString(accountId, null)

    // commit, not apply: a killed process must neither lose a new link nor keep a stale one.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override fun save(accountId: String, deltaLink: String) {
        prefs.edit().putString(accountId, deltaLink).commit()
    }

    @SuppressLint("ApplySharedPref", "UseKtx")
    override fun forget(accountId: String) {
        prefs.edit().remove(accountId).commit()
    }
}

/** A text field; JSON null is no text (optString would give "null"). */
private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

/** The header list of Graph as the text block of a mail; line breaks inside a value cannot make a new field. */
private fun headerBlock(list: JSONArray?): ByteArray? {
    if (list == null) return null
    val text = StringBuilder()
    for (i in 0 until list.length()) {
        val item = list.optJSONObject(i) ?: continue
        val name = item.text("name").trim()
        if (name.isEmpty() || ':' in name) continue
        text.append(name).append(": ").append(item.text("value").replace("\r", " ").replace("\n", " ")).append("\r\n")
    }
    return text.toString().toByteArray(Charsets.ISO_8859_1)
}
