package com.prudii.mail.mail.graph

import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.NewMail

/**
 * A mailbox in memory: folders, mails with a version number, and delta links that expire. Links carry their state:
 * `d|folder|version` is a delta link, `n|folder|from|to|since|offset` a next link of a round.
 */
class FakeGraphMailbox : GraphMailClient {
    class Msg(val id: String, var folder: String, val received: Long, var read: Boolean, var starred: Boolean, var version: Long) {
        var subject = "subject $id"
        var isDraft = false
        var messageId: String? = null

        /** The value of the app's own header, if the mail carries it. */
        var ownId: String? = null

        /** Names of the files added to a draft. */
        val files = mutableListOf<String>()
    }

    private class Gone(val folder: String, val id: String, val version: Long)

    private class Folder(val id: String, val name: String, val parent: String?)

    private val folderMap = linkedMapOf<String, Folder>()
    private val wellKnownMap = linkedMapOf<String, String>()
    val msgs = linkedMapOf<String, Msg>()
    private val gone = mutableListOf<Gone>()
    private var seq = 0L
    private var floor = 0L
    private var counter = 0
    private var frozen: Map<String, Pair<Int, Int>>? = null

    /** Mails per page of a round. */
    var pageSize = 25

    /** A round with a filter ends after this many mails, as Graph does. */
    var cap = 5000

    /** Called with the name of every request, before it is answered: `folders`, `wellKnown`, `delta:<id>`, `older:<id>`, `places`. */
    var hook: suspend (String) -> Unit = {}
    val log = mutableListOf<String>()

    /** The tokens `folders` was asked with. */
    val tokens = mutableListOf<String>()
    val deltaCalls = mutableListOf<Pair<String, String?>>()

    private suspend fun call(name: String) {
        log += name
        hook(name)
    }

    fun folder(id: String, name: String = id, parent: String? = "root", wellKnown: String? = null): String {
        folderMap[id] = Folder(id, name, parent)
        if (wellKnown != null) wellKnownMap[wellKnown] = id
        return id
    }

    fun add(folder: String, received: Long, read: Boolean = false, id: String? = null): String {
        val mail = id ?: "m${++counter}"
        msgs[mail] = Msg(mail, folder, received, read, false, ++seq)
        return mail
    }

    override suspend fun emptyFolder(token: String, folderId: String): Int {
        call("empty:$folderId")
        val ids = msgs.values.filter { it.folder == folderId }.map { it.id }
        for (id in ids) {
            gone += Gone(folderId, id, ++seq)
            msgs.remove(id)
        }
        return ids.size
    }

    fun move(id: String, to: String) {
        val msg = msgs.getValue(id)
        gone += Gone(msg.folder, id, ++seq)
        msg.folder = to
        msg.version = seq
    }

    /** A change made elsewhere, for example at the PC. */
    fun markRead(id: String, read: Boolean) {
        msgs.getValue(id).let { it.read = read; it.version = ++seq }
    }

    /** A change of the content made elsewhere, for example a draft edited at the PC. */
    fun edit(id: String, subject: String) {
        msgs.getValue(id).let { it.subject = subject; it.version = ++seq }
    }

    fun delete(id: String) {
        val msg = msgs.remove(id) ?: return
        gone += Gone(msg.folder, id, ++seq)
    }

    /** Every delta link and next link handed out so far is dead. */
    fun expire() {
        floor = ++seq
    }

    /** From now on `folders()` reports the numbers of this moment, however the mails change. */
    fun freezeCounts() {
        frozen = folderMap.keys.associateWith { counts(it) }
    }

    private fun counts(folder: String): Pair<Int, Int> {
        val inside = msgs.values.filter { it.folder == folder }
        return inside.size to inside.count { !it.read }
    }

    private fun graphMail(m: Msg) = GraphMail(
        m.folder,
        NewMail(
            remoteId = m.id, messageId = "<${m.id}@example.test>", gmailId = null, subject = m.subject, fromName = "from",
            fromAddress = "from@example.test", recipients = "to@example.test", receivedAt = m.received,
            flags = MailFlags(m.read, m.starred), attachments = emptyList(), text = "text ${m.id}", html = null,
        ),
    )

    override suspend fun folders(token: String): List<GraphFolder> {
        tokens += token
        call("folders")
        return folderMap.values.map {
            val (total, unread) = frozen?.get(it.id) ?: counts(it.id)
            GraphFolder(it.id, it.name, it.parent, total, unread)
        }
    }

    override suspend fun wellKnown(token: String, names: List<String>): Map<String, String> {
        call("wellKnown")
        return names.mapNotNull { name -> wellKnownMap[name]?.let { name to it } }.toMap()
    }

    override suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage {
        deltaCalls += folderId to link
        call("delta:$folderId")
        val from: Long?
        val to: Long
        val since: Long
        val offset: Int
        if (link == null) {
            from = null; to = seq; since = sinceMillis; offset = 0
        } else {
            val p = link.split("|")
            when (p[0]) {
                "d" -> { from = p[2].toLong(); to = seq; since = 0; offset = 0; if (from < floor) throw DeltaExpiredException() }
                "n" -> {
                    from = p[2].takeIf { it != "-" }?.toLong(); to = p[3].toLong(); since = p[4].toLong(); offset = p[5].toInt()
                    if (to < floor) throw DeltaExpiredException()
                }
                else -> error("unknown link")
            }
        }
        val changed: List<Msg>
        val removed: List<String>
        if (from == null) {
            changed = msgs.values.filter { it.folder == folderId && it.received >= since && it.version <= to }
                .sortedWith(compareByDescending<Msg> { it.received }.thenBy { it.id }).take(cap)
            removed = emptyList()
        } else {
            changed = msgs.values.filter { it.folder == folderId && it.version > from && it.version <= to }.sortedBy { it.version }
            removed = gone.filter { it.folder == folderId && it.version > from && it.version <= to }.map { it.id }
        }
        val total = changed.size + removed.size
        val end = minOf(total, offset + pageSize)
        val mails = changed.drop(offset).take(end - offset).map(::graphMail)
        val removedHere = removed.drop(maxOf(0, offset - changed.size)).take(maxOf(0, end - maxOf(offset, changed.size)))
        val last = end >= total
        return MailPage(
            mails = mails,
            removedIds = removedHere,
            nextLink = if (last) null else "n|$folderId|${from ?: "-"}|$to|$since|$end",
            deltaLink = if (last) "d|$folderId|$to" else null,
        )
    }

    override suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage {
        call("older:$folderId")
        val offset = link?.split("|")?.get(1)?.toInt() ?: 0
        val items = msgs.values.filter { it.folder == folderId && it.received <= beforeMillis }
            .sortedWith(compareByDescending<Msg> { it.received }.thenBy { it.id })
        val end = minOf(items.size, offset + count)
        return MailPage(
            mails = items.subList(minOf(offset, end), end).map(::graphMail),
            removedIds = emptyList(),
            nextLink = if (end < items.size) "o|$end" else null,
            deltaLink = null,
        )
    }

    override suspend fun places(token: String, ids: List<String>): Map<String, MailPlace?> {
        call("places")
        return ids.associateWith { id -> msgs[id]?.let { MailPlace(it.folder, MailFlags(it.read, it.starred)) } }
    }

    /** Every change request of a client, in order: `read`, `star`, `move`, `delete`. */
    val changes = mutableListOf<String>()

    private fun msg(id: String) = msgs[id] ?: throw GraphGoneException()

    override suspend fun setRead(token: String, id: String, read: Boolean) {
        changes += "read"
        call("read")
        msg(id).let { it.read = read; it.version = ++seq }
    }

    override suspend fun setStarred(token: String, id: String, starred: Boolean) {
        changes += "star"
        call("star")
        msg(id).let { it.starred = starred; it.version = ++seq }
    }

    /** Ids stay the same, as with immutable ids. */
    override suspend fun move(token: String, id: String, folderId: String): String {
        changes += "move"
        call("move")
        msg(id)
        move(id, folderId)
        return id
    }

    override suspend fun delete(token: String, id: String) {
        changes += "delete"
        call("delete")
        msg(id)
        delete(id)
    }

    // ---- sending ----

    /** The name of a request whose answer is lost once: it is done, then fails like a cut connection. */
    var loseAnswerOf: String? = null

    /** Drafts are made in this folder, sent mails land in [sentFolder]. */
    var draftsFolder = "drafts"
    var sentFolder = "sent"
    private var draftCounter = 0

    /** Ids of the drafts that were sent, in order. */
    val sent = mutableListOf<String>()

    private fun lose(name: String) {
        if (loseAnswerOf == name) {
            loseAnswerOf = null
            throw GraphUnavailableException(com.prudii.mail.mail.net.ConnectionTrouble.UNREACHABLE)
        }
    }

    override suspend fun createDraft(token: String, mime: java.io.File): String {
        call("createDraft")
        val text = mime.readText(Charsets.ISO_8859_1)
        val id = "d${++draftCounter}"
        val msg = Msg(id, draftsFolder, 0L, read = true, starred = false, version = ++seq)
        msg.isDraft = true
        msg.messageId = Regex("(?im)^Message-ID:\\s*(\\S+)").find(text)?.groupValues?.get(1)
        msgs[id] = msg
        lose("createDraft")
        return id
    }

    override suspend fun addFile(token: String, draftId: String, file: com.prudii.mail.mail.send.ComposedFile) {
        call("addFile")
        msg(draftId).files += file.name
        lose("addFile")
    }

    override suspend fun sendDraft(token: String, draftId: String) {
        call("send")
        val msg = msg(draftId)
        msg.isDraft = false
        msg.folder = sentFolder
        msg.version = ++seq
        sent += draftId
        lose("send")
    }

    override suspend fun draftState(token: String, id: String): DraftState? {
        call("draftState")
        return msgs[id]?.let { DraftState(it.isDraft, it.folder) }
    }

    override suspend fun idsByMessageId(token: String, messageId: String): List<Pair<String, DraftState>> {
        call("idsByMessageId")
        return msgs.values.filter { it.messageId == messageId }.map { it.id to DraftState(it.isDraft, it.folder) }
    }

    override suspend fun idsByOwnHeader(token: String, value: String): List<String> {
        call("idsByOwnHeader")
        return msgs.values.filter { it.folder == sentFolder && it.ownId == value }.map { it.id }
    }
}
