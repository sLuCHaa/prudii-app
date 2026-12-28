package com.prudii.mail

import com.prudii.mail.mail.imap.decodeHtmlEntities
import android.content.Context
import com.prudii.mail.data.DraftStore
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.FileState
import com.prudii.mail.mail.MailContentLoader
import com.prudii.mail.mail.PartResult
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.rules.HtmlSanitizer
import com.prudii.mail.rules.OwnPart
import com.prudii.mail.rules.OwnPictures
import com.prudii.mail.rules.PictureSource
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.forwardSubject
import com.prudii.mail.rules.replyRecipients
import com.prudii.mail.rules.replyReferences
import com.prudii.mail.rules.replySubject
import java.io.IOException
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Above this many characters the original is quoted as text only, and cut. */
const val MAX_QUOTE_CHARS = 200_000

/**
 * Makes the draft of a reply or a forward from a mail, and loads the files of a forward. Nothing here logs addresses,
 * subjects or texts.
 */
class ReplyFactory(
    private val context: Context,
    private val db: AppDatabase,
    private val drafts: DraftStore,
    private val parts: PartCache,
    private val loader: MailContentLoader,
    private val own: suspend (accountId: String) -> Set<String>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val completeMillis: Long = 15_000,
) {
    private val loading = ConcurrentHashMap.newKeySet<Long>()

    /** The id of the new draft; null: the mail is gone. */
    suspend fun create(mailId: Long, kind: DraftKind): Long? {
        var mail = db.mailDao().byId(mailId) ?: return null
        // A row from before schema 4 first gets its details; offline the reply uses what exists.
        if (!mail.complete && withTimeoutOrNull(completeMillis) { loader.complete(mailId) } == true) mail = db.mailDao().byId(mailId) ?: return null
        val body = db.mailDao().quoteBody(mailId, MAX_QUOTE_CHARS)
        var text = body?.text.orEmpty()
        val html = body?.html
        var tooBig = (body?.textLength ?: 0) > MAX_QUOTE_CHARS || (body?.htmlLength ?: 0) > MAX_QUOTE_CHARS
        var cutNote = false
        if ((body?.textLength ?: 0) == 0 && (body?.htmlLength ?: 0) > 0) {
            // A mail of html only: the text is made from the html, and cut when it is long.
            val start = body?.htmlStart ?: html.orEmpty()
            val derived = plainFromHtml(start)
            cutNote = (body?.htmlLength ?: 0) > start.length || derived.length > MAX_QUOTE_CHARS
            text = derived.take(MAX_QUOTE_CHARS)
        }
        val from = Recipient(mail.fromAddress, mail.fromName)
        val forward = kind == DraftKind.FORWARD
        val people = if (forward) null else replyRecipients(kind == DraftKind.REPLY_ALL, from, mail.replyTo, listOf(mail.recipients), own(mail.accountId))
        // The files of a forward, in the order the reader numbers them.
        val carried = if (forward) mail.attachments + mail.inlineParts else emptyList()
        val quoted = quote(forward, mail.fromName.ifBlank { mail.fromAddress }, mail.fromAddress, mail.subject, mail.recipients, mail.receivedAt, text, html, tooBig, cutNote, carried)
        val draft = DraftEntity(
            accountId = mail.accountId, kind = kind, originalId = mailId,
            inReplyTo = if (forward) null else mail.messageId,
            references = if (forward) emptyList() else replyReferences(mail.references, mail.inReplyTo, mail.messageId),
            to = people?.to.orEmpty(), cc = people?.cc.orEmpty(), bcc = emptyList(),
            subject = if (forward) forwardSubject(mail.subject) else replySubject(mail.subject),
            text = "", quoteText = quoted.first, quoteHtml = quoted.second, createdAt = 0, updatedAt = 0,
        )
        // The draft and its loading rows are made together: a process that ends in between cannot leave a forward without its files.
        val files = if (forward) carried.mapIndexed { index, part ->
            { draftId: Long ->
                DraftFileEntity(
                    draftId = draftId, name = part.name, mime = part.mime, bytes = 0, file = null, originalFile = null, originalBytes = null,
                    useOriginal = false, locationRemoved = false, contentId = part.contentId ?: quoted.third[index], state = FileState.LOADING, source = part,
                )
            }
        } else emptyList()
        val id = drafts.createWithPending(draft, files)
        if (files.isNotEmpty()) resume(id)
        return id
    }

    /** Starts the loading of the files of this draft that are still open; also after a restart. */
    fun resume(draftId: Long) {
        scope.launch { loadFiles(draftId) }
    }

    /** A file that failed is tried again. */
    suspend fun retry(fileId: Long) {
        val row = db.draftDao().file(fileId) ?: return
        if (drafts.reload(fileId)) resume(row.draftId)
    }

    private suspend fun loadFiles(draftId: Long) {
        val mailId = db.draftDao().byId(draftId)?.originalId ?: return
        for (row in db.draftDao().files(draftId)) {
            val source = row.source ?: continue
            if (row.state != FileState.LOADING || !loading.add(row.id)) continue
            try {
                drafts.fillFile(row.id) { out ->
                    val result = parts.get(mailId, source)
                    if (result !is PartResult.Ready) throw IOException()
                    result.file.inputStream().use { it.copyTo(out) }
                }
            } finally {
                loading.remove(row.id)
            }
        }
    }

    /**
     * Text and HTML of the quote, and the Content-IDs given to the [carried] files of a forward that had none but are shown by the HTML
     * (by their index). A file nothing refers to gets none, so it stays an ordinary attachment.
     */
    private fun quote(
        forward: Boolean, name: String, address: String, subject: String, recipients: String, at: Long, text: String, html: String?, tooBig: Boolean, cutNote: Boolean,
        carried: List<AttachmentInfo>,
    ): Triple<String, String?, Map<Int, String>> {
        val cut = text.take(MAX_QUOTE_CHARS)
        val note = if (cutNote || text.length > MAX_QUOTE_CHARS) "\n" + context.getString(R.string.quote_truncated) else ""
        val header = header(forward, name, address, subject, recipients, at)
        val plain = if (forward) header.joinToString("\n") + "\n\n" + cut + note
        else header.single() + "\n" + cut.lines().joinToString("\n") { "> $it" } + note
        if (html == null || tooBig) return Triple(plain, null, emptyMap())
        val ids = HashMap<Int, String>()
        var clean = if (forward) HtmlSanitizer.scan(html, false, CidSource(carried, ids)).html else HtmlSanitizer.clean(html, allowRemoteImages = false)
        if (!forward) clean = clean.replace(Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)) { m -> if (m.value.contains("cid:", ignoreCase = true)) "" else m.value }
        // A picture whose address was cut away (a `blob:` of the sender's machine) is a broken symbol: only its text goes along.
        clean = clean.replace(Regex("<img\\b(?![^>]*\\ssrc\\s*=)[^>]*>", RegexOption.IGNORE_CASE)) { m ->
            Regex("\\salt\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(m.value)?.groupValues?.get(1).orEmpty()
        }
        val head = header.joinToString("<br>") { esc(it) }
        val htmlOut = if (forward) "<p>$head</p>$clean" else "<p>$head</p><blockquote>$clean</blockquote>"
        return Triple(plain, htmlOut, ids)
    }

    /** Points the pictures of a forwarded mail at the `cid:` of the file that carries them. */
    private class CidSource(carried: List<AttachmentInfo>, private val given: MutableMap<Int, String>) : PictureSource {
        private val cids = carried.map { it.contentId }
        private val own = OwnPictures(carried.map { OwnPart(it.name, it.mime, it.contentId, it.location) })

        override fun own(ref: String, alt: String, background: Boolean): String? {
            if (background) return null
            val index = own.find(ref, alt) ?: return null
            val cid = cids[index] ?: given.getOrPut(index) { "forward-$index@prudii.invalid" }
            return "cid:$cid"
        }

        override fun remote(url: String, background: Boolean) = url
    }

    private fun header(forward: Boolean, name: String, address: String, subject: String, recipients: String, at: Long): List<String> {
        val date = Date(at)
        if (!forward) {
            val same = Calendar.getInstance().apply { timeInMillis = now() }.let { n ->
                Calendar.getInstance().apply { time = date }.let { d ->
                    n.get(Calendar.YEAR) == d.get(Calendar.YEAR) && n.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR)
                }
            }
            return if (same) listOf(context.getString(R.string.quote_wrote_time, name, DateFormat.getTimeInstance(DateFormat.SHORT).format(date)))
            else listOf(context.getString(R.string.quote_wrote_date, name, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date)))
        }
        return listOf(
            context.getString(R.string.forward_marker),
            context.getString(R.string.forward_from) + ": " + (if (name == address) address else "$name <$address>"),
            context.getString(R.string.forward_date) + ": " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date),
            context.getString(R.string.forward_subject) + ": " + subject,
            context.getString(R.string.forward_to) + ": " + recipients,
        )
    }

    /** Readable text from html: no script, no style, no tags. */
    private fun plainFromHtml(html: String): String {
        var s = html.replace(Regex("(?is)<(script|style|head)\\b.*?(</\\1\\s*>|$)"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</(p|div|li|tr|h[1-6]|blockquote)\\s*>"), "\n")
            .replace(Regex("<[^>]*>?"), "")
        s = decodeHtmlEntities(s)
        return s.lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
