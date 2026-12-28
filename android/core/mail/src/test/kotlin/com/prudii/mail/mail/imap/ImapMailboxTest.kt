package com.prudii.mail.mail.imap

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.internet.InternetHeaders
import java.time.LocalDate
import java.util.Date
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GreenMail where it can do it, a scripted server where a test needs exact lines. */
class ImapMailboxTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val password = ImapAuth.Password("secret")
    private val client = AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun greenMail(): GreenMail {
        val mail = GreenMail(ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAPS))
        mail.start()
        mail.setUser("user@example.org", "user", "secret")
        closeables += AutoCloseable { mail.stop() }
        return mail
    }

    private fun GreenMail.config() = ImapConfig("localhost", imaps.port, "user", password)

    private fun GreenMail.deliver(message: MimeMessage) = userManager.getUser("user").deliver(message)

    private fun scripted(server: ScriptedImapServer) = server.also { closeables += it }

    private fun ScriptedImapServer.config() = ImapConfig("localhost", port, "user", password)

    private fun message(build: MimeMessage.() -> Unit) =
        MimeMessage(Session.getInstance(Properties())).apply {
            setFrom(InternetAddress("sender@example.org", "J\u00fcrgen M\u00fcller", "UTF-8"))
            setRecipient(Message.RecipientType.TO, InternetAddress("user@example.org"))
            sentDate = Date(1_700_000_000_000)
            build()
            saveChanges()
        }

    private fun GreenMail.load(): List<NewMail> = runBlocking {
        client.mailbox(config()) {
            open("INBOX", writable = false)
            mails(uidsAbove(0))
        }
    }

    @Test
    fun loadsPlainAndHtml() {
        val mail = greenMail()
        val alternative = MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText("Gr\u00fc\u00dfe aus K\u00f6ln", "UTF-8", "plain") })
            addBodyPart(MimeBodyPart().apply { setText("<p>Gr\u00fc\u00dfe <b>aus</b> K\u00f6ln</p>", "UTF-8", "html") })
        }
        val headers = InternetHeaders().apply {
            addHeader("Content-Type", "application/pdf")
            addHeader("Content-Transfer-Encoding", "base64")
            addHeader("Content-Disposition", "attachment; filename=report.pdf")
        }
        val file = MimeBodyPart(headers, java.util.Base64.getMimeEncoder().encode(ByteArray(1500) { 1 }))
        mail.deliver(
            message {
                setSubject("Gr\u00fc\u00dfe f\u00fcr \u00dcbermorgen", "UTF-8")
                setContent(MimeMultipart("mixed").apply {
                    addBodyPart(MimeBodyPart().apply { setContent(alternative) })
                    addBodyPart(file)
                })
            },
        )

        val loaded = mail.load().single()

        assertEquals("Gr\u00fc\u00dfe f\u00fcr \u00dcbermorgen", loaded.subject)
        assertEquals("J\u00fcrgen M\u00fcller", loaded.fromName)
        assertEquals("sender@example.org", loaded.fromAddress)
        assertEquals("user@example.org", loaded.recipients)
        assertEquals("Gr\u00fc\u00dfe aus K\u00f6ln", loaded.text.trim())
        assertTrue(loaded.html.orEmpty().contains("<b>aus</b>"))
        assertEquals(1, loaded.attachments.size)
        assertEquals("report.pdf", loaded.attachments[0].name)
        assertTrue(loaded.attachments[0].bytes >= 1500)
        assertEquals(1_700_000_000_000, loaded.receivedAt)
        assertFalse(loaded.messageId.isNullOrEmpty())
        assertNull(loaded.gmailId)
        // Looking at a mail does not read it.
        val flags = runBlocking { client.mailbox(mail.config()) { open("INBOX", false); flags(1, 1000) } }
        assertEquals(false, flags.getValue(1).read)
    }

    private fun condstoreServer(capabilities: String = "IMAP4rev1 IDLE AUTH=PLAIN CONDSTORE", examineCode: String = "[HIGHESTMODSEQ 90]") = scripted(
        ScriptedImapServer(
            capabilities = capabilities,
            custom = { tag, line ->
                when {
                    " EXAMINE " in line -> {
                        send("* 5 EXISTS")
                        send("* OK [UIDVALIDITY 3] ok")
                        send("* OK [UIDNEXT 20] ok")
                        send("* OK $examineCode ok")
                        send("$tag OK [READ-ONLY] done")
                        true
                    }
                    "CHANGEDSINCE" in line -> {
                        send("* 2 FETCH (UID 12 FLAGS (\\Seen) MODSEQ (80))")
                        send("* 3 FETCH (UID 14 FLAGS (\\Deleted \\Seen) MODSEQ (81))")
                        send("* 4 FETCH (UID 99 FLAGS (\\Seen) MODSEQ (82))")
                        send("$tag OK done")
                        true
                    }
                    " UID SEARCH " in line -> {
                        send("* SEARCH 10 11 12 40")
                        send("$tag OK done")
                        true
                    }
                    else -> false
                }
            },
        ),
    )

    @Test
    fun askedForChangedMarksOnly() {
        val server = condstoreServer()
        runBlocking {
            client.mailbox(server.config()) {
                val state = open("INBOX", writable = false)
                assertEquals(90L, state.highestModSeq)
                val changed = changedFlags(10, 20, 70)
                // out of range gone; \Deleted as null
                assertEquals(setOf(12L, 14L), changed.keys)
                assertEquals(true, changed.getValue(12)!!.read)
                assertNull(changed.getValue(14))
                assertEquals(setOf(10L, 11L, 12L), uidsBetween(10, 20))
            }
        }
        assertTrue(server.commands.any { it.endsWith("EXAMINE INBOX (CONDSTORE)") })
        assertTrue(server.commands.any { it.endsWith("UID FETCH 10:20 (UID FLAGS) (CHANGEDSINCE 70)") })
        assertTrue(server.commands.any { it.endsWith("UID SEARCH UID 10:20 UNDELETED") })
    }

    @Test
    fun withoutTheAbilityNoCondstoreGoesOut() {
        val server = condstoreServer(capabilities = "IMAP4rev1 IDLE AUTH=PLAIN")
        runBlocking {
            client.mailbox(server.config()) {
                assertNull(open("INBOX", writable = false).highestModSeq)
            }
        }
        assertTrue(server.commands.none { "CONDSTORE" in it && "CAPABILITY" !in it })
    }

    @Test
    fun noModSeqMeansNull() {
        val server = condstoreServer(examineCode = "[NOMODSEQ]")
        runBlocking {
            client.mailbox(server.config()) {
                assertNull(open("INBOX", writable = false).highestModSeq)
            }
        }
    }

    @Test
    fun actionsStillSelect() {
        val server = condstoreServer()
        runBlocking {
            client.mailbox(server.config()) {
                runCatching { open("INBOX", writable = true) }
            }
        }
        assertTrue(server.commands.none { "CONDSTORE" in it })
    }

    @Test
    fun htmlOnlyGetsText() {
        val mail = greenMail()
        mail.deliver(
            message {
                setSubject("html")
                setText("<style>p {color:red}</style><script>evil()</script><p>Only <i>html</i></p>", "UTF-8", "html")
            },
        )
        val loaded = mail.load().single()
        assertEquals("Only html", loaded.text)
        assertTrue(loaded.html.orEmpty().contains("<style>"))
    }

    @Test
    fun uidsAboveSkipsTheLast() {
        val mail = greenMail()
        repeat(7) { mail.deliver(message { setSubject("m$it"); setText("t") }) }
        runBlocking {
            client.mailbox(mail.config()) {
                val state = open("INBOX", writable = false)
                assertEquals(7, state.messages)
                assertEquals(8L, state.uidNext)
                assertEquals(listOf(7L), uidsAbove(6))
                assertEquals(emptyList<Long>(), uidsAbove(7))
                assertEquals(listOf(1L, 2L, 3L), uidsBelow(4))
                assertEquals(emptyList<Long>(), uidsBelow(1))
                assertEquals(7, uidsSince(LocalDate.of(2000, 1, 1)).size)
                assertEquals(state, status("INBOX"))
            }
        }
    }

    @Test
    fun foldersOfGreenMail() {
        val mail = greenMail()
        mail.deliver(message { setText("t") })
        val folders = runBlocking { client.mailbox(mail.config()) { folders() } }
        assertTrue(folders.any { it.path == "INBOX" && it.role == FolderRole.INBOX && it.selectable })
    }

    // The scripted mails ------------------------------------------------------------------------

    private val address = "((\"A\" NIL \"a\" \"example.org\"))"
    private fun envelope(date: String?, id: String) =
        "ENVELOPE (${date?.let { "\"$it\"" } ?: "NIL"} \"Subject $id\" $address $address $address " +
            "((\"B\" NIL \"b\" \"example.org\")) NIL NIL NIL \"<$id@example.org>\")"

    private fun textPart(charset: String, size: Int = 5) =
        "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"$charset\") NIL NIL \"7BIT\" $size 1 NIL NIL NIL)"

    private class Fake(
        val envelope: String, val structure: String, val parts: Map<String, ByteArray>,
        /** Raw header block, as the server returns it for HEADER.FIELDS. */
        val headers: String = "", val threadId: String? = null,
        /** The head of a part as the server returns it for BODY[n.MIME]. */
        val mimes: Map<String, String> = emptyMap(),
    )

    /** Answers LIST, SELECT and UID FETCH from [mails]; everything else from the base script. */
    private fun mailServer(
        mails: Map<Long, Fake>, hang: Boolean = false, capabilities: String = "IMAP4rev1 IDLE AUTH=PLAIN", refuseMime: Boolean = false,
    ) = scripted(
        ScriptedImapServer(
            capabilities = capabilities,
            custom = { tag, line ->
                val fetch = Regex("UID FETCH ([0-9,]+) \\((.*)\\)").find(line)
                when {
                    fetch == null -> false
                    Regex("BODY\\.PEEK\\[[0-9.]+\\.MIME\\]").containsMatchIn(fetch.groupValues[2]) -> {
                        val uid = fetch.groupValues[1].toLong()
                        if (refuseMime) {
                            send("$tag NO no head for you")
                        } else {
                            for (m in Regex("BODY\\.PEEK\\[([0-9.]+)\\.MIME\\]").findAll(fetch.groupValues[2])) {
                                val head = mails.getValue(uid).mimes[m.groupValues[1]] ?: continue
                                sendLiteral("* $uid FETCH (UID $uid BODY[${m.groupValues[1]}.MIME]", head.toByteArray(), ")")
                            }
                            send("$tag OK done")
                        }
                        true
                    }
                    Regex("BODY\\.PEEK\\[[0-9.]+\\]<").containsMatchIn(fetch.groupValues[2]) -> {
                        if (hang) {
                            read() // never answers; returns only when the client is gone
                        }
                        val uid = fetch.groupValues[1].toLong()
                        val section = Regex("BODY\\.PEEK\\[([0-9.]+)\\]<0\\.([0-9]+)>").find(line)!!
                        val limit = section.groupValues[2].toInt()
                        val data = mails.getValue(uid).parts.getValue(section.groupValues[1]).let { it.copyOf(minOf(it.size, limit)) }
                        sendLiteral("* $uid FETCH (UID $uid BODY[${section.groupValues[1]}]<0>", data, ")")
                        send("$tag OK done")
                        true
                    }
                    else -> {
                        val items = fetch.groupValues[2]
                        for (uid in fetch.groupValues[1].split(',').map(String::toLong)) {
                            val mail = mails[uid] ?: continue
                            val head = "* $uid FETCH (UID $uid FLAGS (\\Seen) INTERNALDATE \"01-Dec-2026 10:00:00 +0000\"" +
                                (if ("ENVELOPE" in items) " ${mail.envelope}" else "") +
                                (if ("BODYSTRUCTURE" in items) " BODYSTRUCTURE ${mail.structure}" else "") +
                                (if ("X-GM-THRID" in items && mail.threadId != null) " X-GM-THRID ${mail.threadId}" else "")
                            if ("HEADER.FIELDS" in items) {
                                sendLiteral("$head BODY[HEADER.FIELDS (REFERENCES)]", mail.headers.toByteArray(), ")")
                            } else {
                                send("$head)")
                            }
                        }
                        send("$tag OK done")
                        true
                    }
                }
            },
        ),
    )

    @Test
    fun attachmentIsNotLoaded() {
        val structure = "(${textPart("UTF-8")}(\"APPLICATION\" \"PDF\" (\"NAME\" \"a.pdf\") NIL NIL \"BASE64\" 12345 " +
            "NIL (\"ATTACHMENT\" (\"FILENAME\" \"a.pdf\")) NIL) \"MIXED\" (\"BOUNDARY\" \"x\") NIL NIL)"
        val server = mailServer(
            mapOf(1L to Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "1"), structure, mapOf("1" to "hello".toByteArray()))),
        )
        val loaded = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()

        assertEquals("hello", loaded.text)
        assertEquals(listOf(AttachmentInfo("a.pdf", 12345, part = "2", mime = "application/pdf", encoding = "BASE64")), loaded.attachments)
        val requested = server.commands.filter { "BODY.PEEK[1]" in it }
        assertEquals(1, requested.size)
        assertTrue(requested[0], "BODY.PEEK[1]<0.524288>" in requested[0])
        assertFalse(server.commands.any { "BODY.PEEK[2" in it || "BODY[" in it })
    }

    @Test
    fun brokenMailDoesNotStopTheOthers() {
        val good = Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "1"), textPart("UTF-8"), mapOf("1" to "good".toByteArray()))
        val mails = mapOf(
            1L to good,
            // Unknown character set.
            2L to Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "2"), textPart("x-no-such-set"), mapOf("1" to "weird".toByteArray())),
            // No date.
            3L to Fake(envelope(null, "3"), textPart("UTF-8"), mapOf("1" to "no date".toByteArray())),
            // A structure nobody can read.
            4L to Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "4"), "((((\"BROKEN", emptyMap()),
            5L to good,
        )
        val loaded = runBlocking { client.mailbox(mailServer(mails).config()) { mails(listOf(1, 2, 3, 4, 5)) } }

        assertEquals(listOf("1", "2", "3", "4", "5"), loaded.map { it.remoteId })
        assertEquals("weird", loaded[1].text)
        assertEquals("no date", loaded[2].text)
        // Without a date the day of delivery counts: 2026-12-01 10:00 UTC.
        assertEquals(1_796_119_200_000, loaded[2].receivedAt)
        assertEquals("Subject 4", loaded[3].subject)
        assertEquals("", loaded[3].text)
        assertEquals("good", loaded[4].text)
    }

    @Test
    fun hugeTextIsCut() {
        val server = mailServer(
            mapOf(1L to Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "1"), textPart("UTF-8", 20_000_000), mapOf("1" to ByteArray(20_000_000) { 'a'.code.toByte() }))),
        )
        val loaded = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()
        assertEquals(524_288, loaded.text.length)
        assertTrue(server.commands.single { "BODY.PEEK[1]" in it }.contains("<0.524288>"))
    }

    @Test
    fun noselectIsNotSelectable() {
        val server = scripted(
            ScriptedImapServer(custom = { tag, line ->
                if (" LIST " !in line) false else {
                    send("* LIST (\\Noselect \\HasChildren) \"/\" \"[Gmail]\"")
                    send("* LIST (\\HasNoChildren) \"/\" INBOX")
                    send("* LIST (\\HasNoChildren \\Sent) \"/\" \"[Gmail]/Gesendet\"")
                    send("$tag OK done")
                    true
                }
            }),
        )
        val folders = runBlocking { client.mailbox(server.config()) { folders() } }
        assertEquals(listOf(false, true, true), folders.map { it.selectable })
        assertEquals(listOf(FolderRole.CUSTOM, FolderRole.INBOX, FolderRole.SENT), folders.map { it.role })
        assertEquals("Gesendet", folders[2].name)
    }

    @Test
    fun umlautFolderNames() {
        val server = scripted(
            ScriptedImapServer(custom = { tag, line ->
                when {
                    " LIST " in line -> {
                        send("* LIST (\\HasNoChildren) \"/\" \"Entw&APw-rfe\"")
                        send("$tag OK done")
                        true
                    }
                    " SELECT " in line -> {
                        send("* 0 EXISTS")
                        send("* OK [UIDVALIDITY 5] ok")
                        send("* OK [UIDNEXT 9] ok")
                        send("$tag OK [READ-WRITE] done")
                        true
                    }
                    else -> false
                }
            }),
        )
        runBlocking {
            client.mailbox(server.config()) {
                val folder = folders().single()
                assertEquals("Entw&APw-rfe", folder.path)
                assertEquals("Entw\u00fcrfe", folder.name)
                assertEquals(FolderRole.DRAFTS, folder.role)
                assertEquals(com.prudii.mail.mail.imap.FolderState(5, 9, 0), open(folder.path, writable = true))
            }
        }
        // The server gets its own spelling back, and the selecting is writable.
        assertTrue(server.commands.toString(), server.commands.any { it.endsWith(" SELECT Entw&APw-rfe") || it.endsWith(" SELECT \"Entw&APw-rfe\"") })
    }

    @Test
    fun messageIdIsQuoted() {
        val server = scripted(
            ScriptedImapServer(custom = { tag, line ->
                if (" SEARCH " !in line) false else {
                    send("* SEARCH 4 2")
                    send("$tag OK done")
                    true
                }
            }),
        )
        val (quoted, broken) = runBlocking {
            client.mailbox(server.config()) {
                uidsByMessageId("<a\"b\\c@example.org>") to uidsByMessageId("<a@example.org>\r\nZ99 DELETE INBOX")
            }
        }
        assertEquals(listOf(2L, 4L), quoted)
        assertEquals(emptyList<Long>(), broken)
        assertTrue(server.commands.toString(), server.commands.any { it.endsWith(" UID SEARCH HEADER Message-ID \"<a\\\"b\\\\c@example.org>\"") })
        assertEquals(1, server.commands.count { "SEARCH" in it })
        assertFalse(server.commands.any { "DELETE" in it || it.startsWith("Z99") })
    }

    @Test
    fun appendLineAndRefusal() {
        var answer = "OK done"
        val got = mutableListOf<ByteArray>()
        val server = scripted(
            ScriptedImapServer(custom = { tag, line ->
                if (" APPEND " !in line) false else {
                    send("+ go")
                    got += readLiteral(line.substringAfterLast('{').trimEnd('}').toInt())
                    send("$tag $answer")
                    true
                }
            }),
        )
        val payload = byteArrayOf(0x41, 0xC3.toByte(), 0xA4.toByte(), 0x0D, 0x0A, 0x2E)
        runBlocking {
            client.mailbox(server.config()) {
                append("Entw&APw-rfe", setOf("\\Seen"), 1_800_000_000_000L, payload.size.toLong()) { it.write(payload) }
            }
        }
        // The path is the server's own spelling and stays as it is.
        assertTrue(server.commands.toString(), server.commands.any { Regex(" APPEND \"?Entw&APw-rfe\"? \\(\\\\Seen\\) \".+\" \\{6\\}").containsMatchIn(it) })
        assertEquals(payload.toList(), got.single().toList())
        answer = "NO [OVERQUOTA] full"
        val refused = runCatching {
            runBlocking { client.mailbox(server.config()) { append("X", emptySet(), 0, 1) { it.write(1) } } }
        }.exceptionOrNull()
        assertTrue(refused is ImapRefusedException)
        // A writer that gives another length than announced is no APPEND the server could trust.
        val wrong = runCatching {
            runBlocking { client.mailbox(server.config()) { append("X", emptySet(), 0, 2) { it.write(1) } } }
        }.exceptionOrNull()
        assertTrue(wrong is ImapException)
    }

    private val date = "Mon, 1 Dec 2026 10:00:00 +0000"

    private fun simple(id: String, headers: String = "", threadId: String? = null) =
        Fake(envelope(date, id), textPart("UTF-8"), mapOf("1" to "hello".toByteArray()), headers, threadId)

    @Test
    fun headersInOneFetch() {
        val server = mailServer((1L..50L).associateWith { simple("$it", "References: <r$it@example.test>\r\n\r\n") })
        val loaded = runBlocking { client.mailbox(server.config()) { mails((1L..50L).toList()) } }

        assertEquals(50, loaded.size)
        assertEquals(listOf("<r7@example.test>"), loaded[6].references)
        val heads = server.commands.filter { "UID FETCH" in it && "ENVELOPE" in it }
        assertEquals(heads.toString(), 1, heads.size)
        assertTrue(heads[0], "BODYSTRUCTURE" in heads[0] && "BODY.PEEK[HEADER.FIELDS (" in heads[0])
        assertTrue(heads[0], "REFERENCES" in heads[0].uppercase() && "AUTHENTICATION-RESULTS" in heads[0].uppercase())
        // One head request and one text request per mail; nothing else, and nothing that marks a mail read.
        assertEquals(51, server.commands.count { "UID FETCH" in it })
        assertFalse(server.commands.any { "BODY[" in it || "RFC822" in it })
    }

    @Test
    fun foldedHeaders() {
        val raw = "References: <a@example.test>\r\n\t<b@example.test>\r\n\t<c@example.test>\r\n" +
            "Authentication-Results: mx.example.test; spf=pass\r\n" +
            "Authentication-Results: other.example.test; spf=fail\r\n" +
            "List-Id: <l.example.test>\r\nIn-Reply-To: <c@example.test>\r\nReply-To: Re <r@example.test>\r\n\r\n"
        val server = mailServer(mapOf(1L to simple("1", raw)))
        val mail = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()

        assertEquals(listOf("<a@example.test>", "<b@example.test>", "<c@example.test>"), mail.references)
        assertEquals("<c@example.test>", mail.inReplyTo)
        assertEquals(listOf("r@example.test"), mail.replyTo)
        assertEquals("mx.example.test; spf=pass", mail.headers["authentication-results"])
        assertEquals("<l.example.test>", mail.headers["list-id"])
        assertEquals(setOf("authentication-results", "list-id"), mail.headers.keys)
    }

    @Test
    fun gmailThread() {
        val gmail = mailServer(mapOf(1L to simple("1", threadId = "1850000000000000001")), capabilities = "IMAP4rev1 IDLE AUTH=PLAIN X-GM-EXT-1")
        val plain = mailServer(mapOf(1L to simple("1", threadId = "1850000000000000001")))

        val fromGmail = runBlocking { client.mailbox(gmail.config()) { mails(listOf(1)) } }.single()
        val fromPlain = runBlocking { client.mailbox(plain.config()) { mails(listOf(1)) } }.single()

        assertEquals("1850000000000000001", fromGmail.serverThreadId)
        assertTrue(gmail.commands.any { "X-GM-THRID" in it })
        assertNull(fromPlain.serverThreadId)
        assertTrue(plain.commands.none { "X-GM-THRID" in it })
    }

    @Test
    fun sections() {
        val text = textPart("UTF-8")
        val html = "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 40 1 NIL NIL NIL)"
        val image = "(\"IMAGE\" \"PNG\" (\"NAME\" \"logo.png\") \"<logo1@example.test>\" NIL \"BASE64\" 800 NIL (\"INLINE\" (\"FILENAME\" \"logo.png\")) NIL)"
        val pdf = "(\"APPLICATION\" \"PDF\" (\"NAME\" \"a.pdf\") NIL NIL \"BASE64\" 12345 NIL (\"ATTACHMENT\" (\"FILENAME\" \"a.pdf\")) NIL)"
        val structure = "((($text$html \"ALTERNATIVE\" (\"BOUNDARY\" \"a\") NIL NIL)$image \"RELATED\" (\"BOUNDARY\" \"r\") NIL NIL)$pdf \"MIXED\" (\"BOUNDARY\" \"m\") NIL NIL)"
        val parts = mapOf("1.1" to "hi".toByteArray(), "1.1.1" to "hi".toByteArray(), "1.1.2" to "<img src=\"cid:logo1@example.test\">".toByteArray())
        val server = mailServer(mapOf(1L to Fake(envelope(date, "1"), structure, parts)))
        val mail = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()

        assertEquals(listOf("2"), mail.attachments.map { it.part })
        assertEquals("application/pdf", mail.attachments.single().mime)
        assertEquals(listOf("1.2"), mail.inlineParts.map { it.part })
        assertEquals("logo1@example.test", mail.inlineParts.single().contentId)
        assertEquals("image/png", mail.inlineParts.single().mime)
        assertEquals("BASE64", mail.inlineParts.single().encoding)
    }

    @Test
    fun cidWithoutReferenceStaysAnAttachment() {
        val html = "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 40 1 NIL NIL NIL)"
        val image = "(\"IMAGE\" \"PNG\" (\"NAME\" \"logo.png\") \"<logo1@example.test>\" NIL \"BASE64\" 800 NIL (\"INLINE\" (\"FILENAME\" \"logo.png\")) NIL)"
        val structure = "($html$image \"RELATED\" (\"BOUNDARY\" \"r\") NIL NIL)"
        val server = mailServer(mapOf(1L to Fake(envelope(date, "1"), structure, mapOf("1" to "<p>no picture</p>".toByteArray()))))
        val mail = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()

        assertEquals(listOf("2"), mail.attachments.map { it.part })
        assertTrue(mail.inlineParts.isEmpty())
    }

    private val htmlLeaf = "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 40 1 NIL NIL NIL)"
    private fun image(id: String?, name: String?, disposition: String = "INLINE") =
        "(\"IMAGE\" \"PNG\" ${name?.let { "(\"NAME\" \"$it\")" } ?: "NIL"} ${id?.let { "\"<$it>\"" } ?: "NIL"} NIL \"BASE64\" 800 NIL " +
            (if (name == null && id == null) "NIL" else "(\"$disposition\" NIL)") + " NIL)"

    private fun related(html: String, vararg images: String): Pair<Fake, String> {
        val structure = "($htmlLeaf${images.joinToString("")} \"RELATED\" (\"BOUNDARY\" \"r\") NIL NIL)"
        return Fake(envelope(date, "1"), structure, mapOf("1" to html.toByteArray())) to structure
    }

    private fun load(fake: Fake, refuseMime: Boolean = false): Pair<NewMail, ScriptedImapServer> {
        val server = mailServer(mapOf(1L to fake), refuseMime = refuseMime)
        return runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single() to server
    }

    @Test
    fun cidIsComparedAsAnAddress() {
        val (fake, _) = related(
            "<img src=\"cid:logo%40example.test\"><img src=\"cid:a&amp;b@example.test\"><img src=\"cid:pic10@example.test\">",
            image("logo@example.test", "l.png"), image("a&b@example.test", "ab.png"), image("pic1@example.test", "p.png"),
        )
        val (mail, _) = load(fake)
        assertEquals(listOf("2", "3"), mail.inlineParts.map { it.part })
        // cid:pic1 is not cid:pic10.
        assertEquals(listOf("4"), mail.attachments.map { it.part })
    }

    @Test
    fun attachmentPartShownByCidStaysInTheList() {
        val (fake, _) = related("<img src=\"cid:logo@example.test\">", image("logo@example.test", "l.png", "ATTACHMENT"))
        val (mail, _) = load(fake)
        assertEquals(listOf("2"), mail.attachments.map { it.part })
        assertTrue(mail.inlineParts.isEmpty())
    }

    @Test
    fun pictureWithoutNameAndIdIsAPart() {
        val (fake, _) = related("<p>x</p>", image(null, null))
        val (mail, _) = load(fake)
        assertEquals(listOf("attachment.png"), mail.attachments.map { it.name })
        assertEquals(listOf("2"), mail.attachments.map { it.part })
    }

    @Test
    fun contentLocationIsAskedForPicturesThatNobodyShowsByCid() {
        val (base, _) = related(
            "<img src=\"https://pics.example.test/logo.png\"><img src=\"cid:c1@example.test\">",
            image(null, "logo.png"), image("c1@example.test", "c.png"), image(null, "f.png", "ATTACHMENT"),
        )
        val fake = Fake(base.envelope, base.structure, base.parts, mimes = mapOf("2" to "Content-Type: image/png\r\nContent-Location: https://pics.example.test/logo.png\r\n\r\n"))
        val (mail, server) = load(fake)
        // One command, only for the picture that has no cid in the text and is no attachment.
        val asked = server.commands.filter { ".MIME]" in it }
        assertEquals(asked.toString(), 1, asked.size)
        assertTrue(asked[0], "BODY.PEEK[2.MIME]" in asked[0] && "BODY.PEEK[3.MIME]" !in asked[0] && "BODY.PEEK[4.MIME]" !in asked[0])
        assertEquals(listOf("2", "3"), mail.inlineParts.map { it.part })
        assertEquals("https://pics.example.test/logo.png", mail.inlineParts[0].location)
        assertEquals(listOf("4"), mail.attachments.map { it.part })
    }

    @Test
    fun atMostTwentyHeadsInOneCommand() {
        val images = (1..25).map { image(null, "p$it.png") }.toTypedArray()
        val (fake, _) = related("<p>x</p>", *images)
        val (mail, server) = load(fake)
        val asked = server.commands.filter { ".MIME]" in it }
        assertEquals(1, asked.size)
        assertEquals(20, Regex("BODY\\.PEEK").findAll(asked[0]).count())
        assertEquals(25, mail.attachments.size)
    }

    @Test
    fun noPictureNoHeadCommand() {
        val (fake, _) = related("<img src=\"cid:a@example.test\">", image("a@example.test", "a.png"))
        val (_, server) = load(fake)
        assertTrue(server.commands.none { ".MIME]" in it })
    }

    @Test
    fun aRefusedHeadIsIgnored() {
        val (fake, _) = related("<img src=\"https://pics.example.test/logo.png\">", image(null, "logo.png"))
        val (mail, server) = load(fake, refuseMime = true)
        assertTrue(server.commands.any { ".MIME]" in it })
        assertEquals("<img src=\"https://pics.example.test/logo.png\">", mail.html)
        assertEquals(listOf("2"), mail.attachments.map { it.part })
        assertNull(mail.attachments.single().location)
    }

    @Test
    fun brokenHeaders() {
        val server = mailServer(mapOf(1L to simple("1", "\u0000\u0001 no colon here\r\n=?utf-8?Q?=ZZ?=\r\n\r\n")))
        val mail = runBlocking { client.mailbox(server.config()) { mails(listOf(1)) } }.single()

        assertTrue(server.commands.any { "HEADER.FIELDS" in it })
        assertEquals("Subject 1", mail.subject)
        assertEquals("hello", mail.text)
        assertTrue(mail.references.isEmpty() && mail.replyTo.isEmpty() && mail.headers.isEmpty())
        assertNull(mail.inReplyTo)
    }

    @Test
    fun cancelClosesTheSocketInMails(): Unit = runBlocking {
        val structure = textPart("UTF-8")
        val server = mailServer(
            mapOf(1L to Fake(envelope("Mon, 1 Dec 2026 10:00:00 +0000", "1"), structure, mapOf("1" to "x".toByteArray()))),
            hang = true,
        )
        val job = launch(Dispatchers.Default) { client.mailbox(server.config()) { mails(listOf(1)) } }
        withTimeout(5_000) { while (server.commands.none { "BODY.PEEK[1]" in it }) delay(5) }
        withTimeout(2_000) { job.cancelAndJoin() }
        withTimeout(5_000) { while (server.clientsGone.get() != 1) delay(5) }
    }
}
