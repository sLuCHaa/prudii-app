package com.prudii.mail.mail.imap

import java.io.BufferedReader
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Answers with exactly the lines a test wants, over TLS. */
class ScriptedImapServer(
    private val capabilities: String = "IMAP4rev1 IDLE AUTH=PLAIN",
    private val greeting: String? = "* OK ready",
    /** Null: login works. Otherwise the reply without the tag. */
    private val loginReply: String? = null,
    /** Non-null: only these XOAUTH2 tokens are accepted, others get an AUTHENTICATIONFAILED. */
    private val acceptedTokens: Set<String>? = null,
    private val onIdle: Connection.(tag: String) -> Unit = { idleUntilDone(it) },
    /** Asked first with the tag and the whole line; true if it answered. For commands the server has no script for. */
    private val custom: (Connection.(tag: String, line: String) -> Boolean)? = null,
) : AutoCloseable {
    private val server = TestTls.serverSocket()
    private val sockets = CopyOnWriteArrayList<Socket>()

    /** Every line the clients sent. */
    val commands = CopyOnWriteArrayList<String>()
    val clientsGone = AtomicInteger()
    val connections get() = sockets.size
    val port get() = server.localPort

    init {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    sockets += socket
                    thread(isDaemon = true) { serve(socket) }
                }
            } catch (_: IOException) {
                // closed
            }
        }
    }

    inner class Connection(private val socket: Socket) {
        // Latin-1: one char per byte, so literals come through unchanged.
        private val reader: BufferedReader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)

        fun send(line: String) = socket.getOutputStream().run {
            write("$line\r\n".toByteArray())
            flush()
        }

        fun read(): String =
            (reader.readLine() ?: throw IOException("client gone")).also { commands += it }

        /** [size] bytes of a literal the client sends after our continuation, and the line end behind it. */
        fun readLiteral(size: Int): ByteArray {
            val chars = CharArray(size)
            var done = 0
            while (done < size) {
                val n = reader.read(chars, done, size - done)
                if (n < 0) throw IOException("client gone")
                done += n
            }
            reader.readLine()
            return String(chars).toByteArray(Charsets.ISO_8859_1)
        }

        /** A reply with a literal in the middle: [before] {n}, the bytes, then [after]. */
        fun sendLiteral(before: String, data: ByteArray, after: String) = socket.getOutputStream().run {
            write("$before {${data.size}}\r\n".toByteArray())
            write(data)
            write("$after\r\n".toByteArray())
            flush()
        }

        fun close() = socket.close()

        fun idleUntilDone(tag: String) {
            send("+ idling")
            read()
            send("$tag OK done")
        }
    }

    private fun serve(socket: Socket) {
        try {
            with(Connection(socket)) {
                greeting?.let(::send)
                while (true) answer(read())
            }
        } catch (_: IOException) {
            clientsGone.incrementAndGet()
        }
    }

    private fun Connection.answer(line: String) {
        val words = line.split(' ')
        val tag = words[0]
        if (custom?.invoke(this, tag, line) == true) return
        when (words[1]) {
            "CAPABILITY" -> {
                send("* CAPABILITY $capabilities")
                send("$tag OK done")
            }
            "AUTHENTICATE" -> {
                val hasInitialResponse = words.size > 3
                val response = if (hasInitialResponse) words[3] else {
                    send("+ ")
                    read()
                }
                val token = String(java.util.Base64.getDecoder().decode(response))
                    .substringAfter("auth=Bearer ", "").trimEnd('\u0001')
                val refused = acceptedTokens != null && token !in acceptedTokens
                send("$tag ${if (refused) "NO [AUTHENTICATIONFAILED] bad token" else loginReply ?: "OK in"}")
            }
            "LOGIN" -> send("$tag ${loginReply ?: "OK in"}")
            "EXAMINE" -> {
                send("* 3 EXISTS")
                send("$tag OK [READ-ONLY] done")
            }
            "STATUS" -> {
                send("* STATUS INBOX (UIDVALIDITY 1 UIDNEXT 4 MESSAGES 3)")
                send("$tag OK done")
            }
            "LOGOUT" -> {
                send("* BYE bye")
                send("$tag OK done")
            }
            "IDLE" -> onIdle(tag)
            else -> send("$tag BAD unknown")
        }
    }

    override fun close() {
        server.close()
        sockets.forEach { it.close() }
    }
}

/** One mail of a [GmailScript]; [gmailId] is the same for every copy in the labels. */
class GmailMail(val uid: Long, val gmailId: String, var read: Boolean, var starred: Boolean, val messageId: String) {
    var deleted = false

    /** The bytes of a mail that came by APPEND. */
    var raw: ByteArray? = null
}

class GmailBox(val path: String, val attributes: String, val selectable: Boolean = true) {
    val mails = java.util.TreeMap<Long, GmailMail>()
    var next = 1L
}

/**
 * A server that talks like Gmail (or like a plain IMAP server if [gmail] is false): LIST with
 * special-use attributes, EXAMINE, STATUS, UID SEARCH and UID FETCH, with X-GM-MSGID in the answer
 * only for Gmail. Plug [capabilities] and [answer] into a [ScriptedImapServer].
 */
class GmailScript(val gmail: Boolean = true, val move: Boolean = true, val uidPlus: Boolean = true) {
    /** A command word such as "UID MOVE": the server does the work, then drops the connection without a reply. Once. */
    var dropAfter: String? = null
    val boxes = linkedMapOf<String, GmailBox>()
    val capabilities get() = "IMAP4rev1 IDLE AUTH=PLAIN SPECIAL-USE" + (if (gmail) " X-GM-EXT-1" else "") +
        (if (move) " MOVE" else "") + (if (uidPlus) " UIDPLUS" else "")

    fun box(path: String, attributes: String = "\\HasNoChildren", selectable: Boolean = true) =
        boxes.getOrPut(path) { GmailBox(path, attributes, selectable) }

    fun add(path: String, gmailId: String, read: Boolean = false, messageId: String = "<$gmailId@example.org>"): Long {
        val b = box(path)
        val uid = b.next++
        b.mails[uid] = GmailMail(uid, gmailId, read, false, messageId)
        return uid
    }

    private fun leaveAllBut(keep: GmailBox, gmailId: String) =
        boxes.values.filter { it !== keep }.forEach { b -> b.mails.values.removeAll { it.gmailId == gmailId } }

    /** Some other program moves the mail to the trash. */
    fun trashElsewhere(gmailId: String, trash: String) {
        val old = boxes.values.firstNotNullOf { b -> b.mails.values.firstOrNull { it.gmailId == gmailId } }
        add(trash, gmailId, old.read, old.messageId)
        leaveAllBut(box(trash), gmailId)
    }

    /** Every copy of the mail changes, as on the real server. */
    fun setRead(gmailId: String, read: Boolean) = boxes.values.forEach { b -> b.mails.values.filter { it.gmailId == gmailId }.forEach { it.read = read } }

    private var selected: GmailBox? = null

    private fun flags(m: GmailMail) = "FLAGS (${listOfNotNull("\\Seen".takeIf { m.read }, "\\Flagged".takeIf { m.starred }, "\\Deleted".takeIf { m.deleted }).joinToString(" ")})"

    private val address = "((\"A\" NIL \"a\" \"example.org\"))"
    private fun envelope(m: GmailMail) =
        "ENVELOPE (\"Mon, 1 Dec 2026 10:00:00 +0000\" \"Subject ${m.uid}\" $address $address $address ((\"B\" NIL \"b\" \"example.org\")) NIL NIL NIL \"${m.messageId}\")"

    private fun pathOf(raw: String) = raw.trim().removeSurrounding("\"")

    fun answer(c: ScriptedImapServer.Connection, tag: String, line: String): Boolean = with(c) {
        val command = line.substringAfter(' ')
        when {
            command.startsWith("LIST ") -> {
                boxes.values.forEach { send("* LIST (${it.attributes}${if (it.selectable) "" else " \\Noselect"}) \"/\" \"${it.path}\"") }
                send("$tag OK done")
            }
            command.startsWith("EXAMINE ") || command.startsWith("SELECT ") -> {
                val b = boxes[pathOf(command.substringAfter(' '))]
                if (b == null || !b.selectable) send("$tag NO no such folder") else {
                    selected = b
                    send("* ${b.mails.size} EXISTS")
                    send("* OK [UIDVALIDITY 1] ok")
                    send("* OK [UIDNEXT ${b.next}] ok")
                    send("$tag OK [READ-ONLY] done")
                }
            }
            command.startsWith("STATUS ") -> {
                val b = boxes[pathOf(command.substringAfter(' ').substringBefore(" ("))]
                if (b == null) send("$tag NO no such folder") else {
                    send("* STATUS \"${b.path}\" (UIDVALIDITY 1 UIDNEXT ${b.next} MESSAGES ${b.mails.size})")
                    send("$tag OK done")
                }
            }
            command.startsWith("UID SEARCH ") -> search(tag, command.substringAfter("UID SEARCH "))
            command.startsWith("UID FETCH ") -> fetch(tag, command.substringAfter("UID FETCH "))
            command.startsWith("UID STORE ") -> store(tag, command.substringAfter("UID STORE "))
            command.startsWith("APPEND ") -> append(tag, command)
            command.startsWith("UID COPY ") || command.startsWith("UID MOVE ") -> transfer(tag, command)
            command.startsWith("UID EXPUNGE ") -> {
                val uid = command.substringAfter("UID EXPUNGE ").trim().toLong()
                selected!!.mails.entries.removeAll { it.key == uid && it.value.deleted }
                send("$tag OK done")
            }
            else -> return false
        }
        true
    }

    /** Every APPEND line the server took in, with its flags. */
    val appended = mutableListOf<String>()

    private fun ScriptedImapServer.Connection.append(tag: String, command: String) {
        val match = Regex("^APPEND (?:\"([^\"]*)\"|(\\S+)) ?(?:\\(([^)]*)\\))? ?(?:\"[^\"]*\")? ?\\{(\\d+)\\+?\\}$").matchEntire(command)
        if (match == null) {
            send("$tag BAD bad append")
            return
        }
        val path = match.groupValues[1].ifEmpty { match.groupValues[2] }
        val flags = match.groupValues[3]
        val size = match.groupValues[4]
        send("+ go")
        val bytes = readLiteral(size.toInt())
        val to = boxes[path]
        if (to == null) {
            send("$tag NO [TRYCREATE] no such folder")
            return
        }
        val id = Regex("(?im)^Message-ID:[ \\t]*(\\S+)").find(String(bytes, Charsets.ISO_8859_1))?.groupValues?.get(1) ?: "<none>"
        val uid = to.next++
        to.mails[uid] = GmailMail(uid, "app$uid", "\\Seen" in flags, false, id).also { it.raw = bytes }
        appended += "$path ($flags)"
        if (dropAfter == "APPEND") {
            dropAfter = null
            close()
            return
        }
        send("$tag OK [APPENDUID 1 $uid] done")
    }

    private fun ScriptedImapServer.Connection.store(tag: String, rest: String) {
        val (uid, mode, flagList) = rest.split(' ', limit = 3)
        val on = mode.startsWith("+")
        selected!!.mails[uid.toLong()]?.let { m ->
            if ("\\Seen" in flagList) m.read = on
            if ("\\Flagged" in flagList) m.starred = on
            if ("\\Deleted" in flagList) m.deleted = on
        }
        send("$tag OK done")
    }

    private fun ScriptedImapServer.Connection.transfer(tag: String, command: String) {
        val moving = command.startsWith("UID MOVE ")
        val (uid, target) = command.substringAfter(' ').substringAfter(' ').split(' ', limit = 2)
        val from = selected!!
        val m = from.mails[uid.toLong()]
        if (m != null) {
            val to = box(pathOf(target))
            to.mails[to.next] = GmailMail(to.next, m.gmailId, m.read, m.starred, m.messageId).also { to.next++ }
            if (moving) from.mails.remove(m.uid)
            // One mail with labels, not copies: in the trash it loses all the others.
            if (gmail && "\\Trash" in to.attributes) leaveAllBut(to, m.gmailId)
        }
        if (dropAfter == if (moving) "UID MOVE" else "UID COPY") {
            dropAfter = null
            close()
            return
        }
        send("$tag OK done")
    }

    private fun ScriptedImapServer.Connection.search(tag: String, criteria: String) {
        val b = selected!!
        val uids = when {
            criteria.startsWith("SINCE ") -> b.mails.keys.toList()
            criteria.startsWith("HEADER Message-ID ") ->
                criteria.substringAfter("HEADER Message-ID ").trim().removeSurrounding("\"").let { id ->
                    b.mails.values.filter { it.messageId == id }.map { it.uid }
                }
            gmail && criteria.startsWith("X-GM-MSGID ") ->
                b.mails.values.filter { it.gmailId == criteria.substringAfter(' ').trim() }.map { it.uid }
            criteria.startsWith("UID ") -> {
                val (from, to) = criteria.substringAfter("UID ").split(':')
                // Like a real server: "n:*" always includes the last mail.
                val high = if (to == "*") Long.MAX_VALUE else to.toLong()
                val low = from.toLong()
                b.mails.keys.filter { it in low..high || (to == "*" && it == b.mails.lastKey()) }
            }
            else -> emptyList()
        }
        send("* SEARCH ${uids.joinToString(" ")}".trimEnd())
        send("$tag OK done")
    }

    private fun ScriptedImapServer.Connection.fetch(tag: String, rest: String) {
        val b = selected!!
        val set = rest.substringBefore(' ')
        val items = rest.substringAfter(' ').trim().removePrefix("(").removeSuffix(")")
        if (Regex("BODY\\.PEEK\\[[0-9.]+\\]").containsMatchIn(items)) {
            val uid = set.toLong()
            val m = b.mails[uid]
            if (m != null) sendLiteral("* $uid FETCH (UID $uid BODY[1]<0>", "text ${m.uid}".toByteArray(), ")")
            send("$tag OK done")
            return
        }
        val uids = if (':' in set) {
            val (from, to) = set.split(':')
            b.mails.keys.filter { it in from.toLong()..to.toLong() }
        } else set.split(',').map(String::toLong).filter { it in b.mails }
        for (uid in uids) {
            val m = b.mails.getValue(uid)
            val line = StringBuilder("* $uid FETCH (UID $uid ${flags(m)}")
            if ("INTERNALDATE" in items) line.append(" INTERNALDATE \"01-Dec-2026 10:00:00 +0000\"")
            if ("ENVELOPE" in items) line.append(" ${envelope(m)}")
            if ("BODYSTRUCTURE" in items) {
                line.append(" BODYSTRUCTURE (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL)")
            }
            if ("X-GM-MSGID" in items && gmail) line.append(" X-GM-MSGID ${m.gmailId}")
            send("$line)")
        }
        send("$tag OK done")
    }
}
