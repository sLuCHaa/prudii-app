package com.prudii.mail.mail.imap

import com.prudii.mail.data.MAIL_HEADERS
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.RemoteFolder
import jakarta.mail.Flags
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeUtility
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.eclipse.angus.mail.iap.Argument
import org.eclipse.angus.mail.iap.BadCommandException
import org.eclipse.angus.mail.iap.CommandFailedException
import org.eclipse.angus.mail.iap.ConnectionException
import org.eclipse.angus.mail.iap.ProtocolException
import org.eclipse.angus.mail.iap.Literal
import org.eclipse.angus.mail.iap.Response
import org.eclipse.angus.mail.imap.protocol.BODY
import org.eclipse.angus.mail.imap.protocol.BODYSTRUCTURE
import org.eclipse.angus.mail.imap.protocol.ENVELOPE
import org.eclipse.angus.mail.imap.protocol.FLAGS
import org.eclipse.angus.mail.imap.protocol.FetchResponse
import org.eclipse.angus.mail.imap.protocol.IMAPResponse
import org.eclipse.angus.mail.imap.protocol.INTERNALDATE
import org.eclipse.angus.mail.imap.protocol.MailboxInfo
import org.eclipse.angus.mail.imap.protocol.Status
import org.eclipse.angus.mail.imap.protocol.UID

/**
 * Reads folders and mails on one connection. Every function throws [ImapException] if the
 * connection fails; the messages never hold server replies, which may contain addresses.
 */
interface ImapMailbox {
    /** The server is Gmail (ability X-GM-EXT-1). */
    val isGmail: Boolean

    suspend fun folders(): List<RemoteFolder>

    suspend fun status(path: String): FolderState

    /** Selects the folder; [writable] false only looks. */
    suspend fun open(path: String, writable: Boolean): FolderState

    /** UIDs of the open folder, ascending. */
    suspend fun uidsSince(day: LocalDate): List<Long>

    suspend fun uidsAbove(uid: Long): List<Long>

    suspend fun uidsBelow(uid: Long): List<Long>

    suspend fun uidsByMessageId(messageId: String): List<Long>

    /** Only on Gmail: the mail with this id (X-GM-MSGID), which is the same in every label. */
    suspend fun uidsByGmailId(gmailId: String): List<Long> = throw UnsupportedOperationException("uidsByGmailId")

    suspend fun flags(fromUid: Long, toUid: Long): Map<Long, MailFlags>

    /**
     * Only the marks that changed after change number [since] (CONDSTORE), for the UIDs from [fromUid] to [toUid].
     * Null as value: marked \Deleted. Only after [open] gave a [FolderState.highestModSeq].
     */
    suspend fun changedFlags(fromUid: Long, toUid: Long, since: Long): Map<Long, MailFlags?> = throw UnsupportedOperationException("changedFlags")

    /** The UIDs from [fromUid] to [toUid] that exist, without the ones marked \Deleted. */
    suspend fun uidsBetween(fromUid: Long, toUid: Long): Set<Long> = throw UnsupportedOperationException("uidsBetween")

    /**
     * The mails of these UIDs, in this order. A mail that is broken still comes, with what could
     * be read. A UID the server no longer has is left out. Reads only; nothing is marked read.
     */
    suspend fun mails(uids: List<Long>): List<NewMail>

    /**
     * Only after [open] with writable = true. A NO or BAD of the server is an [ImapRefusedException].
     */
    suspend fun setFlag(uid: Long, flag: MailFlag, on: Boolean)

    /** UID MOVE; without MOVE: COPY, \Deleted, then [expunge]. */
    suspend fun move(uid: Long, targetPath: String)

    /** UID EXPUNGE for exactly this mail; without UIDPLUS nothing, as a plain EXPUNGE would hit others. */
    suspend fun expunge(uid: Long)

    /**
     * Removes every mail of the open folder for good: \Deleted on all of them, then EXPUNGE. Only after [open] with
     * writable = true, and only for a folder whose whole content may go (the trash).
     */
    suspend fun deleteAll(): Unit = throw UnsupportedOperationException("deleteAll")

    /**
     * Writes one part, decoded, to [out] in chunks of [PART_CHUNK] bytes; nothing is marked read. The section is
     * the one of [com.prudii.mail.data.db.AttachmentInfo.part], [encoding] its transfer encoding. A part the server
     * does not have is an [ImapRefusedException].
     */
    suspend fun part(uid: Long, section: String, encoding: String?, out: OutputStream): Unit =
        throw UnsupportedOperationException("part")

    /**
     * Puts one mail into [path], with exactly [bytes] bytes, which [write] produces. The server's wish to stop (NO, BAD) is
     * an [ImapRefusedException]. Without an answer the mail may be there anyway: look for it before another try.
     */
    suspend fun append(path: String, flags: Set<String>, receivedAt: Long, bytes: Long, write: (OutputStream) -> Unit): Unit =
        throw UnsupportedOperationException("append")
}

const val PART_CHUNK = 512 * 1024

enum class MailFlag(internal val atom: String) { SEEN("\\Seen"), FLAGGED("\\Flagged"), DELETED("\\Deleted") }

private const val FETCH_CHUNK = 100
private val SEARCH_DATE = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH)

private class Head(
    val flags: MailFlags,
    val date: Date?,
    val envelope: ENVELOPE?,
    val structure: BODYSTRUCTURE?,
    val gmailId: String?,
    val threadId: String? = null,
    /** The raw block of the requested header fields; null if not asked for or not read. */
    val headers: ByteArray? = null,
)

internal class SessionMailbox(private val session: ImapSession) : ImapMailbox {
    override val isGmail: Boolean get() = session.isGmail()

    override suspend fun folders(): List<RemoteFolder> {
        val listed = session.exchange {
            execute("LIST \"\" \"*\"").filterIsInstance<IMAPResponse>()
                .filter { it.isUnTagged && it.keyEquals("LIST") }
                .mapNotNull { listedFolder(it) }
        }
        val roles = assignRoles(listed)
        return listed.mapIndexed { i, f ->
            RemoteFolder(f.path, displayName(f.path, f.delimiter), roles[i], isSelectable(f.attributes))
        }
    }

    private fun listedFolder(r: IMAPResponse): ListedFolder? = try {
        val attributes = r.readSimpleList()?.toList().orEmpty()
        val delimiter = r.readString()?.singleOrNull()
        val path = r.readAtomString()
        if (path.isNullOrEmpty()) null else ListedFolder(path, attributes, delimiter)
    } catch (_: Exception) {
        null
    }

    override suspend fun status(path: String): FolderState = session.exchange {
        val args = Argument().writeString(path).writeAtom("(UIDVALIDITY UIDNEXT MESSAGES)")
        val reply = execute("STATUS", args).filterIsInstance<IMAPResponse>()
            .firstOrNull { it.isUnTagged && it.keyEquals("STATUS") }
        val status = reply?.let(::Status)
        if (status == null || status.uidvalidity < 0 || status.uidnext < 0) {
            throw ImapUnavailableException("incomplete status")
        }
        FolderState(status.uidvalidity, status.uidnext, status.total)
    }

    /** The folder was opened to look and the server gave a change number; only then [changedFlags] is allowed. */
    private var condstoreOpen = false

    override suspend fun open(path: String, writable: Boolean): FolderState {
        condstoreOpen = false
        var condstore = false
        val info = session.exchange {
            // For actions, a folder the server refuses is a refusal, not trouble to retry blindly.
            if (writable) {
                refusable { MailboxInfo(execute("SELECT", Argument().writeString(path))) }
            } else if (hasCapability("CONDSTORE")) {
                condstore = true
                MailboxInfo(execute("EXAMINE", Argument().writeString(path).writeAtom("(CONDSTORE)")))
            } else {
                MailboxInfo(execute("EXAMINE", Argument().writeString(path)))
            }
        }
        if (info.uidvalidity < 0) throw ImapUnavailableException("incomplete folder")
        val modSeq = if (!condstore) null else info.highestmodseq.takeIf { it > 0 }
        condstoreOpen = modSeq != null
        // Not every server names UIDNEXT when selecting.
        val uidNext = if (info.uidnext >= 0) info.uidnext else status(path).uidNext
        return FolderState(info.uidvalidity, uidNext, maxOf(info.total, 0), modSeq)
    }

    override suspend fun uidsSince(day: LocalDate) = search("SINCE ${SEARCH_DATE.format(day)}")

    override suspend fun uidsAbove(uid: Long): List<Long> =
        // The range "uid+1:*" always includes the last mail, even if it is below.
        search("UID ${uid + 1}:*").filter { it > uid }

    override suspend fun uidsBelow(uid: Long): List<Long> =
        if (uid <= 1) emptyList() else search("UID 1:${uid - 1}").filter { it < uid }

    override suspend fun uidsByMessageId(messageId: String): List<Long> {
        // A header can not hold a line break, so no mail matches; and none may reach the wire.
        if (messageId.any { it == '\r' || it == '\n' || it == '\u0000' }) return emptyList()
        return session.exchange {
            val args = Argument().writeAtom("HEADER").writeAtom("Message-ID").writeString(messageId)
            searchResult(execute("UID SEARCH", args))
        }
    }

    override suspend fun uidsByGmailId(gmailId: String): List<Long> {
        require(gmailId.isNotEmpty() && gmailId.all { it in '0'..'9' }) { "bad id" }
        return search("$GMAIL_MESSAGE_ID $gmailId")
    }

    private suspend fun search(criteria: String): List<Long> =
        session.exchange { searchResult(execute("UID SEARCH $criteria")) }

    override suspend fun flags(fromUid: Long, toUid: Long): Map<Long, MailFlags> {
        if (fromUid > toUid || fromUid < 1) return emptyMap()
        return session.exchange {
            val result = sortedMapOf<Long, MailFlags>()
            for (r in execute("UID FETCH $fromUid:$toUid (UID FLAGS)").filterIsInstance<FetchResponse>()) {
                val uid = r.getItem(UID::class.java)?.uid ?: continue
                val flags = r.getItem(FLAGS::class.java) ?: continue
                // A mail marked \Deleted is as good as gone: it must vanish here, too.
                if (flags.contains(Flags.Flag.DELETED)) continue
                if (uid in fromUid..toUid) result[uid] = flags.toMailFlags()
            }
            result
        }
    }

    override suspend fun changedFlags(fromUid: Long, toUid: Long, since: Long): Map<Long, MailFlags?> {
        check(condstoreOpen) { "no change number" }
        if (fromUid > toUid || fromUid < 1) return emptyMap()
        return session.exchange {
            val result = sortedMapOf<Long, MailFlags?>()
            for (r in execute("UID FETCH $fromUid:$toUid (UID FLAGS) (CHANGEDSINCE $since)").filterIsInstance<FetchResponse>()) {
                val uid = r.getItem(UID::class.java)?.uid ?: continue
                val flags = r.getItem(FLAGS::class.java) ?: continue
                if (uid in fromUid..toUid) result[uid] = if (flags.contains(Flags.Flag.DELETED)) null else flags.toMailFlags()
            }
            result
        }
    }

    override suspend fun uidsBetween(fromUid: Long, toUid: Long): Set<Long> {
        if (fromUid > toUid || fromUid < 1) return emptySet()
        return search("UID $fromUid:$toUid UNDELETED").filter { it in fromUid..toUid }.toSet()
    }

    override suspend fun mails(uids: List<Long>): List<NewMail> {
        val result = mutableListOf<NewMail>()
        for (chunk in uids.distinct().chunked(FETCH_CHUNK)) {
            val heads = heads(chunk)
            for (uid in chunk) {
                val head = heads[uid] ?: continue
                result += build(uid, head)
            }
        }
        return result
    }

    /**
     * One command for the chunk. A mail whose answer the library can not read is missing
     * from it; those are asked again one by one, with less each time.
     */
    private suspend fun heads(chunk: List<Long>): Map<Long, Head> {
        val gmail = isGmail
        val found = fetchHeads(chunk.joinToString(","), structure = true, envelope = true, gmail = gmail, fields = true)
            .filterKeys { it in chunk }.toMutableMap()
        for (uid in chunk.filter { it !in found }) {
            val head = fetchHeads("$uid", structure = false, envelope = true, gmail = gmail, fields = true)[uid]
                ?: fetchHeads("$uid", structure = false, envelope = false, gmail = gmail, fields = false)[uid]
            if (head != null) found[uid] = head
        }
        return found
    }

    private suspend fun fetchHeads(set: String, structure: Boolean, envelope: Boolean, gmail: Boolean, fields: Boolean): Map<Long, Head> {
        val items = buildString {
            append("UID FLAGS INTERNALDATE")
            if (envelope) append(" ENVELOPE")
            if (structure) append(" BODYSTRUCTURE")
            if (gmail) append(" $GMAIL_MESSAGE_ID $GMAIL_THREAD_ID")
            if (fields) append(" BODY.PEEK[HEADER.FIELDS (${(THREAD_HEADERS + MAIL_HEADERS).joinToString(" ")})]")
        }
        return session.exchange {
            val heads = mutableMapOf<Long, Head>()
            for (r in execute("UID FETCH $set ($items)").filterIsInstance<FetchResponse>()) {
                val uid = r.getItem(UID::class.java)?.uid ?: continue
                heads[uid] = Head(
                    flags = r.getItem(FLAGS::class.java)?.toMailFlags() ?: MailFlags(read = false, starred = false),
                    date = r.getItem(INTERNALDATE::class.java)?.date,
                    envelope = r.getItem(ENVELOPE::class.java),
                    structure = r.getItem(BODYSTRUCTURE::class.java),
                    gmailId = (r.extensionItems?.get(GMAIL_MESSAGE_ID) as? String)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) },
                    threadId = (r.extensionItems?.get(GMAIL_THREAD_ID) as? String)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) },
                    headers = headerBlock(r),
                )
            }
            heads
        }
    }

    override suspend fun setFlag(uid: Long, flag: MailFlag, on: Boolean) {
        session.exchange {
            refusable { execute("UID STORE $uid ${if (on) "+" else "-"}FLAGS.SILENT (${flag.atom})") }
        }
    }

    override suspend fun move(uid: Long, targetPath: String) {
        if (session.exchange { hasCapability("MOVE") }) {
            session.exchange { refusable { execute("UID MOVE $uid", Argument().writeString(targetPath)) } }
            return
        }
        session.exchange { refusable { execute("UID COPY $uid", Argument().writeString(targetPath)) } }
        setFlag(uid, MailFlag.DELETED, true)
        expunge(uid)
    }

    override suspend fun append(path: String, flags: Set<String>, receivedAt: Long, bytes: Long, write: (OutputStream) -> Unit) {
        require(bytes in 0..Int.MAX_VALUE && flags.all { f -> f.all { it.isLetterOrDigit() || it == '\\' } }) { "bad append" }
        val literal = object : Literal {
            override fun size() = bytes.toInt()

            override fun writeTo(out: OutputStream) {
                var written = 0L
                val counting = object : java.io.FilterOutputStream(out) {
                    override fun write(b: Int) { out.write(b); written++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); written += len }
                }
                write(counting)
                // The server counts bytes: a wrong length would turn the next lines into data.
                if (written != bytes) throw java.io.IOException("length")
            }
        }
        session.exchange {
            val args = Argument().writeString(path)
            if (flags.isNotEmpty()) args.writeAtom(flags.joinToString(" ", "(", ")"))
            args.writeString(INTERNALDATE.format(Date(receivedAt)))
            args.writeBytes(literal)
            refusable { execute("APPEND", args) }
        }
    }

    override suspend fun expunge(uid: Long) {
        session.exchange {
            if (hasCapability("UIDPLUS")) refusable { execute("UID EXPUNGE $uid") }
        }
    }

    override suspend fun deleteAll() {
        // Nothing to flag in an empty folder; some servers refuse the range then.
        if (uidsAbove(0).isEmpty()) return
        session.exchange { refusable { execute("UID STORE 1:* +FLAGS.SILENT (${MailFlag.DELETED.atom})") } }
        session.exchange { refusable { execute("EXPUNGE") } }
    }

    override suspend fun part(uid: Long, section: String, encoding: String?, out: OutputStream) {
        if (section.isEmpty() || section.any { !(it.isDigit() || it == '.') }) throw ImapRefusedException(false)
        val decoder = TransferDecoder(out, encoding)
        var start = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val chunk = partChunk(uid, section, start)
            if (chunk == null) {
                // No data at the start: the part is not there. Later: the part ended exactly at the last chunk.
                if (start == 0L) throw ImapRefusedException(false)
                break
            }
            decoder.write(chunk)
            if (chunk.size < PART_CHUNK) break
            start += chunk.size
        }
        decoder.finish()
    }

    private suspend fun partChunk(uid: Long, section: String, start: Long): ByteArray? = session.exchange {
        val reply = refusable { execute("UID FETCH $uid (BODY.PEEK[$section]<$start.$PART_CHUNK>)") }
        reply.filterIsInstance<FetchResponse>()
            .mapNotNull { it.getItem(BODY::class.java)?.byteArray }
            .firstOrNull()
            ?.let { it.bytes.copyOfRange(it.start, it.start + it.count) }
            ?.takeIf { it.isNotEmpty() }
    }

    private suspend fun build(uid: Long, head: Head): NewMail {
        val html = layoutOf(head.structure).html?.let { text(uid, it) }
        var layout = layoutOf(head.structure, html)
        if (html != null && layout.locationProbes.isNotEmpty()) {
            val found = locations(uid, layout.locationProbes)
            if (found.isNotEmpty()) layout = layoutOf(head.structure, html, found)
        }
        val plain = layout.plain?.let { text(uid, it) }
        val envelope = head.envelope
        val from = envelope?.from?.firstOrNull()
        val fields = parseHeaderFields(head.headers)
        return NewMail(
            remoteId = uid.toString(),
            messageId = envelope?.messageId?.takeIf { it.isNotBlank() },
            gmailId = head.gmailId,
            subject = envelope?.subject?.let(::decodeHeader).orEmpty(),
            fromName = from?.personal?.let(::decodeHeader).orEmpty(),
            fromAddress = from?.address.orEmpty(),
            recipients = ((envelope?.to ?: emptyArray()) + (envelope?.cc ?: emptyArray()))
                .mapNotNull(InternetAddress::getAddress).joinToString(", "),
            // Without a Date header, the day the server got the mail.
            receivedAt = (envelope?.date ?: head.date)?.time ?: 0L,
            flags = head.flags,
            attachments = layout.attachments,
            text = plain ?: html?.let(::htmlToText).orEmpty(),
            html = html,
            inReplyTo = fields.inReplyTo,
            references = fields.references,
            serverThreadId = head.threadId,
            replyTo = fields.replyTo,
            headers = fields.headers,
            inlineParts = layout.inlineParts,
        )
    }

    /**
     * Content-Location of the parts at [sections], from their heads, in one command. The structure has no field for it. Any
     * failure of the server gives nothing: the pictures then stay attachments.
     */
    private suspend fun locations(uid: Long, sections: List<String>): Map<String, String> {
        val found = session.exchange {
            val reply = try {
                execute("UID FETCH $uid (${sections.joinToString(" ") { "BODY.PEEK[$it.MIME]" }})")
            } catch (e: ConnectionException) {
                throw e
            } catch (_: ProtocolException) {
                return@exchange null
            }
            val result = linkedMapOf<String, String>()
            for (response in reply.filterIsInstance<FetchResponse>()) {
                for (i in 0 until response.itemCount) {
                    val body = response.getItem(i) as? BODY ?: continue
                    val section = body.section?.removeSuffix(".MIME")?.takeIf { it in sections } ?: continue
                    val bytes = body.byteArray?.let { it.bytes.copyOfRange(it.start, it.start + it.count) } ?: continue
                    contentLocationOf(bytes)?.let { result[section] = it }
                }
            }
            result
        }
        return found.orEmpty()
    }

    /** One text part, at most [MAX_PART_BYTES] of it, or null if the server does not give it. */
    private suspend fun text(uid: Long, part: TextPart): String? {
        val bytes = session.exchange {
            val reply = try {
                execute("UID FETCH $uid (BODY.PEEK[${part.section}]<0.$MAX_PART_BYTES>)")
            } catch (e: ConnectionException) {
                throw e
            } catch (_: ProtocolException) {
                return@exchange null
            }
            reply.filterIsInstance<FetchResponse>()
                .mapNotNull { it.getItem(BODY::class.java) }
                .firstNotNullOfOrNull { body ->
                    body.byteArray?.let { it.bytes.copyOfRange(it.start, it.start + minOf(it.count, MAX_PART_BYTES)) }
                        ?.let { data -> data to (body.byteArray.count >= MAX_PART_BYTES) }
                }
        } ?: return null
        return decodeText(bytes.first, part, cut = bytes.second)
    }
}

/** The block of header fields of a FETCH answer, whatever its exact section name. */
private fun headerBlock(r: FetchResponse): ByteArray? = try {
    r.getItem(BODY::class.java)?.byteArray?.let { it.bytes.copyOfRange(it.start, it.start + it.count) }
} catch (_: Exception) {
    null
}

private fun Flags.toMailFlags() = MailFlags(contains(Flags.Flag.SEEN), contains(Flags.Flag.FLAGGED))

private fun decodeHeader(raw: String): String = try {
    MimeUtility.decodeText(raw)
} catch (_: Exception) {
    raw
}

/** The tagged answer is checked; a NO or BAD becomes a [ProtocolException]. */
private fun ImapWire.execute(command: String, args: Argument? = null): Array<Response> {
    val replies = command(command, args)
    handleResult(replies[replies.size - 1])
    return replies
}

/** A NO or BAD of the server; connection trouble passes through. */
private fun <T> refusable(call: () -> T): T = try {
    call()
} catch (e: CommandFailedException) {
    throw ImapRefusedException(isTemporaryRefusal(e))
} catch (_: BadCommandException) {
    throw ImapRefusedException(false)
}

private fun searchResult(replies: Array<Response>): List<Long> =
    replies.filterIsInstance<IMAPResponse>()
        .filter { it.isUnTagged && it.keyEquals("SEARCH") }
        .flatMap { it.rest.orEmpty().trim().split(' ').mapNotNull(String::toLongOrNull) }
        .distinct().sorted()
