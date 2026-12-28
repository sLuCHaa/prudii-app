package com.prudii.mail.proto

import com.prudii.mail.MAX_QUOTE_CHARS
import com.prudii.mail.PartCache
import com.prudii.mail.SENDER_NAME_MAX
import com.prudii.mail.SenderSettings
import com.prudii.mail.ReplyFactory
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.FileState
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailBodyEntity
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.mail.MailContentLoader
import com.prudii.mail.mail.PartResult
import com.prudii.mail.ComposeBridge
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.threadKey
import com.prudii.mail.sync.UNDO_MILLIS
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private val MINE2 = IMAP.copy(user = "anna@example.test")

/** One part of a mail as it went out: its headers and its decoded bytes. */
private class Sent(val headers: String, val body: ByteArray) {
    val text get() = String(body, Charsets.UTF_8)
}

private fun header(raw: String, name: String): String {
    val head = raw.substringBefore("\r\n\r\n")
    val m = Regex("(?im)^$name:(.*(?:\\r?\\n[ \\t].*)*)").find(head) ?: return ""
    return m.groupValues[1].replace(Regex("\\r?\\n[ \\t]+"), " ").trim()
}

private fun decode(headers: String, body: String): ByteArray = when {
    headers.contains("base64", ignoreCase = true) -> java.util.Base64.getMimeDecoder().decode(body.trim())
    headers.contains("quoted-printable", ignoreCase = true) -> {
        val out = java.io.ByteArrayOutputStream()
        val s = body.replace("=\r\n", "")
        var i = 0
        while (i < s.length) {
            if (s[i] == '=' && i + 2 < s.length + 0 && s.substring(i + 1, i + 3).all { it.isDigit() || it in 'A'..'F' }) {
                out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3
            } else { out.write(s[i].code); i++ }
        }
        out.toByteArray()
    }
    else -> body.toByteArray(Charsets.ISO_8859_1)
}

private fun partsOf(raw: String): List<Sent> {
    val headers = raw.substringBefore("\r\n\r\n")
    val body = raw.substringAfter("\r\n\r\n", "")
    val boundary = Regex("boundary=\"?([^\";\\r\\n]+)").find(headers)?.groupValues?.get(1)
        ?: return listOf(Sent(headers, decode(headers, body)))
    return body.split("--$boundary").drop(1).filter { it.isNotBlank() && !it.startsWith("--") }.flatMap { partsOf(it.removePrefix("\r\n")) }
}

/** Gives parts from memory; "offline" lets every load fail. */
private class FakeLoader(var online: Boolean = true) : MailContentLoader {
    var completed = 0
    override suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult {
        if (!online) return PartResult.Offline
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(part.bytes.toInt()) { 7 })
        return PartResult.Ready(target)
    }
    var hang = false
    override suspend fun complete(mailId: Long): Boolean { completed++; if (hang) awaitCancellation(); return online }
}

@RunWith(RobolectricTestRunner::class)
class ReplyFactoryTest : ProtoTestBase() {
    @get:Rule val tmp = TemporaryFolder()

    private var added = false
    private val loader = FakeLoader()
    private val scope = CoroutineScope(Dispatchers.IO)

    private fun factory() = ReplyFactory(
        app, sync.mail.db, sync.drafts, PartCache(tmp.newFolder(), loader), loader,
        own = { setOf("anna@example.test") }, scope = scope, completeMillis = 300,
    )

    private fun send(draftId: Long): String {
        assertTrue(runBlocking { ComposeBridge(app, sync).send(draftId) } is QueueMail.Queued)
        app.now += UNDO_MILLIS + 1_000
        runBlocking { sync.outboxRunner.run() }
        return app.server.sources.last()
    }

    private fun mail(
        subject: String = "Termin", from: String = "mara@example.test", recipients: String = "anna@example.test",
        text: String = "Hallo\nWelt", html: String? = null, replyTo: List<String> = emptyList(), messageId: String? = "<m1@example.test>",
        inReplyTo: String? = null, references: List<String> = emptyList(), role: FolderRole = FolderRole.INBOX,
        attachments: List<AttachmentInfo> = emptyList(), inline: List<AttachmentInfo> = emptyList(), complete: Boolean = true,
    ): Long = runBlocking {
        if (!added) { addAccount("a", MINE2); added = true }
        val dao = sync.mail.db.folderDao()
        val folder = dao.insert(FolderEntity(accountId = "a", path = "p${System.nanoTime()}", name = role.name, role = role, selectable = true, uidValidity = 1, syncedUpTo = 0, backfillTo = 0, serverUidNext = 1, serverMessages = 1, flagsCheckedAt = null, syncedAt = null))
        val id = sync.mail.db.mailDao().insertMail(
            MailEntity(
                accountId = "a", folderId = folder, remoteId = "1", messageId = messageId, gmailId = null, subject = subject,
                fromName = "Mara Klein", fromAddress = from, recipients = recipients, receivedAt = START, preview = "", read = true, starred = false,
                attachments = attachments, replyTo = replyTo, inlineParts = inline, complete = complete, inReplyTo = inReplyTo, references = references,
            ),
        )
        sync.mail.db.mailDao().insertBody(MailBodyEntity(id, subject, from, text, html))
        id
    }

    private fun draftOf(id: Long) = runBlocking { sync.drafts.draft(id).first()!! }

    private fun waitFor(what: () -> Boolean) = runBlocking {
        repeat(100) { if (!what()) delay(50) }
        assertTrue(what())
    }

    @Test fun replyAll() {
        val id = mail(recipients = "b@example.test, ANNA@Example.test, c@example.test, d@example.test")
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY_ALL)!! })
        assertEquals(DraftKind.REPLY_ALL, d.draft.kind)
        assertEquals(listOf("mara@example.test"), d.draft.to.map { it.address })
        assertEquals(listOf("b@example.test", "c@example.test", "d@example.test"), d.draft.cc.map { it.address })
        assertEquals("a", d.draft.accountId)
        assertTrue(d.files.isEmpty())
    }

    @Test fun reply_uses_account_of_mail() {
        val first = mail()
        runBlocking { addAccount("b", IMAP.copy(user = "bob@example.test")) }
        val folder = runBlocking {
            sync.mail.db.folderDao().insert(FolderEntity(accountId = "b", path = "pb", name = "INBOX", role = FolderRole.INBOX, selectable = true, uidValidity = 1, syncedUpTo = 0, backfillTo = 0, serverUidNext = 1, serverMessages = 1, flagsCheckedAt = null, syncedAt = null))
        }
        val second = runBlocking {
            sync.mail.db.mailDao().insertMail(
                MailEntity(accountId = "b", folderId = folder, remoteId = "1", messageId = "<mb@example.test>", gmailId = null, subject = "s", fromName = "", fromAddress = "mara@example.test", recipients = "bob@example.test", receivedAt = START, preview = "", read = true, starred = false, attachments = emptyList(), complete = true),
            )
        }
        assertEquals("a", draftOf(runBlocking { factory().create(first, DraftKind.REPLY)!! }).draft.accountId)
        assertEquals("b", draftOf(runBlocking { factory().create(second, DraftKind.REPLY)!! }).draft.accountId)
    }

    @Test fun replyToReplacesTheSender() {
        val id = mail(replyTo = listOf("list@example.test"))
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY)!! })
        assertEquals(listOf("list@example.test"), d.draft.to.map { it.address })
    }

    @Test fun replyToOwn() {
        val id = mail(from = "anna@example.test", recipients = "b@example.test", role = FolderRole.SENT)
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY)!! })
        assertEquals(listOf("b@example.test"), d.draft.to.map { it.address })
    }

    @Test fun threads() {
        val id = mail(references = listOf("<r1@example.test>", "<r2@example.test>"), inReplyTo = "<r2@example.test>")
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY)!! }).draft
        assertEquals("<m1@example.test>", d.inReplyTo)
        assertEquals(listOf("<r1@example.test>", "<r2@example.test>", "<m1@example.test>"), d.references)
        val old = draftOf(runBlocking { factory().create(mail2(), DraftKind.REPLY)!! }).draft
        assertEquals(listOf("<m2@example.test>"), old.references)
        val fwd = draftOf(runBlocking { factory().create(id, DraftKind.FORWARD)!! }).draft
        assertTrue(fwd.references.isEmpty())
        assertNull(fwd.inReplyTo)
    }

    private fun mail2(): Long = runBlocking {
        val folder = sync.mail.db.folderDao().insert(FolderEntity(accountId = "a", path = "p${System.nanoTime()}", name = "X", role = FolderRole.CUSTOM, selectable = true, uidValidity = 1, syncedUpTo = 0, backfillTo = 0, serverUidNext = 1, serverMessages = 1, flagsCheckedAt = null, syncedAt = null))
        sync.mail.db.mailDao().insertMail(
            MailEntity(accountId = "a", folderId = folder, remoteId = "9", messageId = "<m2@example.test>", gmailId = null, subject = "x", fromName = "", fromAddress = "z@example.test", recipients = "", receivedAt = START, preview = "", read = true, starred = false, attachments = emptyList()),
        )
    }

    @Test fun subjects() {
        assertEquals("Re: Termin", draftOf(runBlocking { factory().create(mail(subject = "AW: Termin"), DraftKind.REPLY)!! }).draft.subject)
        assertEquals("Fwd: X", draftOf(runBlocking { factory().create(mail(subject = "Fwd: X"), DraftKind.FORWARD)!! }).draft.subject)
    }

    @Test fun hugeOriginal() {
        val big = "<p>" + "a".repeat(3 * 1024 * 1024) + "</p>"
        val id = mail(html = big, text = "b".repeat(3 * 1024 * 1024))
        val draftId = runBlocking { factory().create(id, DraftKind.REPLY)!! }
        val d = draftOf(draftId).draft
        assertNull(d.quoteHtml)
        assertTrue(d.quoteText!!.length < MAX_QUOTE_CHARS + 500)
        assertTrue(d.quoteText!!.length > MAX_QUOTE_CHARS)
    }

    @Test fun quoteIsClean() {
        val html = "<p>Hi</p><script>alert(1)</script><form action=\"http://example.test/x\"><input name=a></form>" +
            "<img src=\"http://example.test/pixel.png\"><img src=\"cid:c1\">"
        val id = mail(html = html)
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY)!! }).draft
        val q = d.quoteHtml!!
        assertFalse(q.contains("script", ignoreCase = true))
        assertFalse(q.contains("<form", ignoreCase = true))
        assertFalse(q.contains("pixel.png"))
        assertFalse(q.contains("cid:"))
        assertTrue(q.contains("Hi"))
    }

    @Test fun forwardFiles() {
        val files = listOf(AttachmentInfo("a.pdf", 10, "2", "application/pdf"), AttachmentInfo("b.txt", 5, "3", "text/plain"))
        val inline = listOf(AttachmentInfo("i.png", 4, "4", "image/png", contentId = "c1"))
        val id = mail(html = "<p>x<img src=\"cid:c1\"></p>", attachments = files, inline = inline)
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        assertEquals(3, draftOf(draftId).files.size)
        waitFor { draftOf(draftId).files.all { it.state == FileState.READY } }
        val rows = draftOf(draftId).files
        assertEquals(setOf("a.pdf", "b.txt", "i.png"), rows.map { it.name }.toSet())
        assertEquals("c1", rows.single { it.name == "i.png" }.contentId)
        assertTrue(draftOf(draftId).draft.quoteHtml!!.contains("cid:c1"))
        val reply = runBlocking { factory().create(id, DraftKind.REPLY)!! }
        assertTrue(draftOf(reply).files.isEmpty())
    }

    @Test fun forwardGivesAPictureWithoutContentIdOne() {
        val files = listOf(AttachmentInfo("plan.pdf", 10, "2", "application/pdf"), AttachmentInfo("foto.png", 4, "3", "image/png"))
        val id = mail(html = "<p>x<img src=\"blob:https://example.test/1234\" alt=\"foto.png\"></p>", attachments = files)
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        waitFor { draftOf(draftId).files.all { it.state == FileState.READY } }
        val rows = draftOf(draftId).files
        val cid = rows.single { it.name == "foto.png" }.contentId
        assertNotNull(cid)
        assertNull(rows.single { it.name == "plan.pdf" }.contentId)
        val q = draftOf(draftId).draft.quoteHtml!!
        assertTrue(q.contains("src=\"cid:$cid\""))
        assertFalse(q.contains("blob:"))
    }

    @Test fun forwardKeepsTheContentIdItHas() {
        val inline = listOf(AttachmentInfo("i.png", 4, "4", "image/png", contentId = "c1"))
        val id = mail(html = "<p><img src=\"cid:C1\"></p>", inline = inline)
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        waitFor { draftOf(draftId).files.all { it.state == FileState.READY } }
        assertEquals("c1", draftOf(draftId).files.single().contentId)
        assertTrue(draftOf(draftId).draft.quoteHtml!!.contains("src=\"cid:c1\""))
    }

    @Test fun brokenBlobPictureIsNotTaken() {
        val html = "<p>Hi</p><img src=\"blob:https://example.test/xyz\"><img alt=\"Foto\" src=\"blob:https://example.test/abc\">"
        for (kind in listOf(DraftKind.REPLY, DraftKind.FORWARD)) {
            val q = draftOf(runBlocking { factory().create(mail(html = html), kind)!! }).draft.quoteHtml!!
            assertFalse("$kind $q", q.contains("blob:"))
            assertFalse("$kind $q", Regex("<img\\b(?![^>]*\\bsrc=)", RegexOption.IGNORE_CASE).containsMatchIn(q))
            assertTrue(q.contains("Hi"))
        }
    }

    @Test fun forwardOffline() {
        loader.online = false
        val id = mail(attachments = listOf(AttachmentInfo("a.pdf", 10, "2", "application/pdf")))
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        waitFor { draftOf(draftId).files.all { it.state == FileState.FAILED } }
        loader.online = true
        runBlocking { factory().retry(draftOf(draftId).files.single().id) }
        waitFor { draftOf(draftId).files.all { it.state == FileState.READY } }
    }

    @Test fun oldRowIsCompletedFirst() {
        val id = mail(complete = false)
        assertNotNull(runBlocking { factory().create(id, DraftKind.REPLY) })
        assertEquals(1, loader.completed)
    }

    @Test fun originalDeleted() {
        val id = mail()
        val draftId = runBlocking { factory().create(id, DraftKind.REPLY)!! }
        sync.mail.db.openHelper.writableDatabase.execSQL("DELETE FROM mails WHERE id = $id")
        val d = draftOf(draftId).draft
        assertTrue(d.quoteText!!.contains("Hallo"))
        assertNull(runBlocking { factory().create(id, DraftKind.REPLY) })
    }

    private fun withSignature(kind: DraftKind, onReply: Boolean = true, onNew: Boolean = true): Long {
        sync.settings.setSender("a", SenderSettings(signature = "Gruß\nAlex", onReply = onReply, onNew = onNew))
        val id = mail(text = "Frage")
        return runBlocking { sync.replies.create(id, kind)!! }
    }

    private fun typed(draftId: Long, own: String) = runBlocking {
        val d = sync.drafts.draft(draftId).first()!!.draft
        assertTrue(sync.drafts.save(d.copy(text = own + d.text)))
    }

    /** What opening the compose screen does: the account's signature becomes the block of the draft. */
    private fun open(draftId: Long): String? = runBlocking {
        val bridge = ComposeBridge(app, sync)
        val d = sync.drafts.draft(draftId).first()!!.draft
        bridge.accountSignatureHtml(d.accountId, d.kind)?.also { bridge.setDraftSignature(draftId, it) }
    }

    private fun plain(raw: String) = partsOf(raw).first { it.headers.contains("text/plain", ignoreCase = true) }.text

    @Test fun replyHasAnEmptyTextAndTheSignatureAsBlock() {
        for (kind in listOf(DraftKind.REPLY, DraftKind.REPLY_ALL, DraftKind.FORWARD)) {
            val draft = withSignature(kind)
            assertEquals("", draftOf(draft).draft.text)
            assertEquals("Gruß<br>Alex", open(draft))
            typed(draft, "Meine Antwort")
            val text = plain(send(draft)).replace("\r\n", "\n")
            val own = text.indexOf("Meine Antwort")
            val sig = text.indexOf("Gruß\nAlex")
            val quote = text.indexOf("Frage")
            assertTrue("$kind", own in 0 until sig)
            assertTrue("$kind", sig in 0 until quote)
            assertTrue("$kind", text.substring(own, sig).endsWith("\n\n-- \n"))
        }
    }

    @Test fun switchOffGivesNoBlock() {
        val draft = withSignature(DraftKind.REPLY, onReply = false)
        assertEquals("", draftOf(draft).draft.text)
        assertNull(open(draft))
        typed(draft, "Meine Antwort")
        assertFalse(plain(send(draft)).contains("Alex"))
    }

    @Test fun senderName() {
        sync.settings.setSender("a", SenderSettings(name = "Übung, Alex"))
        val id = mail()
        val from = header(send(runBlocking { sync.replies.create(id, DraftKind.REPLY)!! }), "From")
        // The name travels as an encoded word, so the comma cannot split it; the address stays alone in the angle brackets.
        val word = Regex("^=\\?utf-8\\?B\\?([^?]+)\\?= <anna@example.test>$").find(from)
        assertNotNull(from, word)
        assertEquals("Übung, Alex", String(java.util.Base64.getDecoder().decode(word!!.groupValues[1]), Charsets.UTF_8))
    }

    @Test fun newDraftHasAnEmptyTextAndTheSignatureAsBlock() {
        mail()
        sync.settings.setSender("a", SenderSettings(signature = "Gruß\nAlex"))
        val id = runBlocking { ComposeBridge(app, sync).newDraft("a")!! }
        assertEquals("", draftOf(id).draft.text)
        assertEquals("Gruß<br>Alex", open(id))
        sync.settings.setSender("a", SenderSettings(signature = "Gruß\nAlex", onNew = false))
        val off = runBlocking { ComposeBridge(app, sync).newDraft("a")!! }
        assertEquals("", draftOf(off).draft.text)
        assertNull(open(off))
    }

    @Test fun theHtmlSignatureBeatsTheTextOne() {
        mail()
        sync.settings.setSender("a", SenderSettings(signature = "Text"))
        sync.signatures.set("a", "<p>Html</p>")
        val id = runBlocking { ComposeBridge(app, sync).newDraft("a")!! }
        assertEquals("<p>Html</p>", open(id))
    }

    @Test fun signatureEdgeSpaces() {
        mail()
        sync.settings.setSender("a", SenderSettings(signature = "  \n Gruß\nAlex \n\n "))
        val id = runBlocking { ComposeBridge(app, sync).newDraft("a")!! }
        assertEquals("Gruß<br>Alex", open(id))
    }

    @Test fun longSenderNameIsFolded() {
        val name = "Übung ÄÖÜ ".repeat(10).trim()
        sync.settings.setSender("a", SenderSettings(name = name))
        val id = mail()
        val raw = send(runBlocking { sync.replies.create(id, DraftKind.REPLY)!! })
        val head = raw.substringBefore("\r\n\r\n")
        val block = Regex("(?im)^From:(.*(?:\\r?\\n[ \\t].*)*)").find(head)!!.value
        assertTrue(block.lines().all { it.length <= 78 })
        val text = Regex("=\\?utf-8\\?B\\?([^?]+)\\?=").findAll(block)
            .joinToString("") { String(java.util.Base64.getDecoder().decode(it.groupValues[1]), Charsets.UTF_8) }
        assertEquals(name.take(SENDER_NAME_MAX), text)
        assertTrue(block.contains("<anna@example.test>"))
    }

    @Test fun senderNameEmpty() {
        sync.settings.setSender("a", SenderSettings(name = "  "))
        val id = mail()
        assertEquals("anna@example.test", header(send(runBlocking { sync.replies.create(id, DraftKind.REPLY)!! }), "From"))
    }

    @Test fun sentMailJoinsTheThread() {
        val id = mail(references = listOf("<r1@example.test>", "<r2@example.test>"), inReplyTo = "<r2@example.test>")
        val raw = send(runBlocking { factory().create(id, DraftKind.REPLY)!! })
        val refs = header(raw, "References").split(Regex("\\s+")).filter { it.isNotEmpty() }
        assertEquals(listOf("<r1@example.test>", "<r2@example.test>", "<m1@example.test>"), refs)
        assertEquals("<m1@example.test>", header(raw, "In-Reply-To"))
        val sentKey = threadKey(null, refs, header(raw, "In-Reply-To"), "<new@example.test>") { null }
        val originalKey = threadKey(null, listOf("<r1@example.test>", "<r2@example.test>"), "<r2@example.test>", "<m1@example.test>") { null }
        assertEquals(originalKey, sentKey)
    }

    @Test fun sentMailJoinsTheThreadOfAnOldMail() {
        val id = mail()
        val raw = send(runBlocking { factory().create(id, DraftKind.REPLY)!! })
        val refs = header(raw, "References").split(Regex("\\s+")).filter { it.isNotEmpty() }
        assertEquals(threadKey(null, emptyList(), null, "<m1@example.test>") { null }, threadKey(null, refs, header(raw, "In-Reply-To"), "<new@example.test>") { null })
    }

    @Test fun sentQuoteIsClean() {
        val html = "<p>Hi</p><script>alert(1)</script><form action=\"http://example.test/x\"><input name=a></form>" +
            "<img src=\"http://example.test/pixel.png\"><img src=\"cid:c1\">"
        val id = mail(html = html)
        val raw = send(runBlocking { factory().create(id, DraftKind.REPLY)!! })
        val all = partsOf(raw).joinToString("\n") { it.text }
        assertTrue(all.contains("Hi"))
        assertFalse(all.contains("<script", ignoreCase = true))
        assertFalse(all.contains("<form", ignoreCase = true))
        assertFalse(all.contains("pixel.png"))
        assertFalse(all.contains("alert(1)"))
    }

    @Test fun sentForwardCarriesAllFiles() {
        val files = listOf(AttachmentInfo("a.pdf", 10, "2", "application/pdf"), AttachmentInfo("b.txt", 5, "3", "text/plain"))
        val inline = listOf(AttachmentInfo("i.png", 4, "4", "image/png", contentId = "c1"))
        val id = mail(html = "<p>x<img src=\"cid:c1\"></p>", attachments = files, inline = inline)
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        waitFor { draftOf(draftId).files.all { it.state == FileState.READY } }
        // A forward goes to someone the user types.
        val d = draftOf(draftId).draft
        runBlocking { sync.drafts.save(d.copy(to = listOf(com.prudii.mail.rules.Recipient("zu@example.test")))) }
        val raw = send(draftId)
        val parts = partsOf(raw)
        assertEquals(10, parts.single { it.headers.contains("a.pdf") }.body.size)
        assertEquals(5, parts.single { it.headers.contains("b.txt") }.body.size)
        assertEquals(4, parts.single { it.headers.contains("Content-ID: <c1>") }.body.size)
        assertTrue(parts.any { it.text.contains("cid:c1") })
    }

    @Test fun offlineForwardCannotBeSent() {
        loader.online = false
        val id = mail(attachments = listOf(AttachmentInfo("a.pdf", 10, "2", "application/pdf")))
        val draftId = runBlocking { factory().create(id, DraftKind.FORWARD)!! }
        waitFor { draftOf(draftId).files.all { it.state == FileState.FAILED } }
        val d = draftOf(draftId).draft
        runBlocking { sync.drafts.save(d.copy(to = listOf(com.prudii.mail.rules.Recipient("zu@example.test")))) }
        assertEquals(QueueMail.DraftGone, runBlocking { ComposeBridge(app, sync).send(draftId) })
        assertTrue(runBlocking { sync.outbox.items().first() }.isEmpty())
        assertTrue(app.server.delivered.isEmpty())
    }

    @Test fun hugeOriginalOpensAfterRestart() {
        val id = mail(html = "<p>" + "a".repeat(3 * 1024 * 1024) + "</p>", text = "b".repeat(3 * 1024 * 1024))
        val draftId = runBlocking { factory().create(id, DraftKind.REPLY)!! }
        val again = app.createSync()
        val d = runBlocking { again.drafts.draft(draftId).first() }!!.draft
        assertNull(d.quoteHtml)
        assertTrue(d.quoteText!!.length > MAX_QUOTE_CHARS)
    }

    @Test fun htmlOnlyHugeMailIsQuotedAsCutText() {
        val id = mail(text = "", html = "<p>" + "Wort ".repeat(100_000) + "</p>")
        val d = draftOf(runBlocking { factory().create(id, DraftKind.REPLY)!! }).draft
        assertNull(d.quoteHtml)
        assertTrue(d.quoteText!!.contains("Wort"))
        assertTrue(d.quoteText!!.contains("[Truncated]"))
        assertFalse(d.quoteText!!.contains("<p>"))
    }

    @Test fun completeThatHangsDoesNotHoldTheReply() {
        loader.hang = true
        val id = mail(complete = false)
        assertNotNull(runBlocking { factory().create(id, DraftKind.REPLY) })
    }
}
