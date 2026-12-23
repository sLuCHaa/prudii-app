package com.prudii.mail.proto

import com.prudii.mail.MAX_QUOTE_CHARS
import com.prudii.mail.PartCache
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
import java.io.File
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

/** Gives parts from memory; "offline" lets every load fail. */
private class FakeLoader(var online: Boolean = true) : MailContentLoader {
    var completed = 0
    override suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult {
        if (!online) return PartResult.Offline
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(part.bytes.toInt()) { 7 })
        return PartResult.Ready(target)
    }
    override suspend fun complete(mailId: Long): Boolean { completed++; return online }
}

@RunWith(RobolectricTestRunner::class)
class ReplyFactoryTest : ProtoTestBase() {
    @get:Rule val tmp = TemporaryFolder()

    private var added = false
    private val loader = FakeLoader()
    private val scope = CoroutineScope(Dispatchers.IO)

    private fun factory() = ReplyFactory(
        app, sync.mail.db, sync.drafts, PartCache(tmp.newFolder(), loader), loader,
        own = { setOf("anna@example.test") }, scope = scope,
    )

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
}
