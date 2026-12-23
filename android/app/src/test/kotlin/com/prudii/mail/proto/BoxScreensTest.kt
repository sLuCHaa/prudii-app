package com.prudii.mail.proto

import com.prudii.mail.SenderSettings
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import com.prudii.mail.sync.UNDO_MILLIS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val MINE_BOX = IMAP.copy(user = "anna@example.test")

class BoxScreensTest : ProtoTestBase() {
    private fun draft(accountId: String, text: String = "Hallo", to: List<Recipient> = listOf(Recipient("to@example.test")), subject: String = "Betreff"): Long =
        runBlocking {
            sync.drafts.create(
                DraftEntity(
                    accountId = accountId, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                    to = to, cc = emptyList(), bcc = emptyList(), subject = subject, text = text, quoteText = null, quoteHtml = null,
                    createdAt = 0, updatedAt = 0,
                ),
            )
        }

    private fun queue(draftId: Long): Long = (runBlocking { sync.outbox.queue(draftId) } as QueueMail.Queued).id

    private fun run() = runBlocking { sync.outboxRunner.run() }
    private fun items() = runBlocking { sync.outbox.items().first() }
    private fun counts() = runBlocking { sync.boxes.counts().first() }

    @Test
    fun editFailed() {
        addAccount("a", MINE_BOX)
        app.server.loginOk = false
        val id = queue(draft("a"))
        app.now += UNDO_MILLIS + 1_000
        run()
        val failed = items().single()
        assertEquals(OutboxState.FAILED, failed.mail.state)
        assertEquals(OutboxReason.LOGIN, failed.mail.reason)
        val firstMessageId = failed.mail.messageId

        val draftId = runBlocking { sync.boxes.edit(id) }
        assertNotNull(draftId)
        assertTrue(items().isEmpty())
        assertEquals(listOf(draftId), runBlocking { sync.boxes.drafts().first() }.map { it.id })

        app.server.loginOk = true
        val again = queue(draftId!!)
        assertNotEquals(id, again)
        assertNotEquals(firstMessageId, items().single().mail.messageId)
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun raceWithWorker() {
        addAccount("a", MINE_BOX)
        val draftId = draft("a")
        val id = queue(draftId)
        var during: Long? = -1
        app.server.uploading = { during = sync.boxes.edit(id) }
        app.now += UNDO_MILLIS + 1_000
        run()
        assertNull(during)
        // No second draft: the mail went out and nothing is open again.
        assertTrue(runBlocking { sync.boxes.drafts().first() }.isEmpty())
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun onlyTheSignatureIsEmpty() {
        addAccount("a", MINE_BOX)
        sync.settings.setSender("a", SenderSettings(signature = "Anna", onNew = true))
        draft("a", text = "\n\nAnna", to = emptyList(), subject = "")
        draft("a", text = "", to = emptyList(), subject = "")
        assertEquals(0, counts().drafts)
        val real = draft("a", text = "\n\nAnna", to = emptyList(), subject = "Etwas")
        val others = draft("a", text = "Hallo", to = emptyList(), subject = "")
        assertEquals(listOf(others, real).sorted(), runBlocking { sync.boxes.drafts().first() }.map { it.id }.sorted())
        assertEquals(2, counts().drafts)
    }

    @Test
    fun countsFollowTheMails() {
        addAccount("a", MINE_BOX)
        assertEquals(0, counts().outbox)
        val draftId = draft("a")
        assertEquals(1, counts().drafts)
        queue(draftId)
        // A mail in the outbox is not a draft any more.
        assertEquals(0, counts().drafts)
        assertEquals(1, counts().outbox)
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(0, counts().outbox)
        assertFalse(counts().trouble > 0)
    }

    @Test
    fun failedMailIsTrouble() {
        addAccount("a", MINE_BOX)
        app.server.loginOk = false
        queue(draft("a"))
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, counts().trouble)
        assertEquals(1, counts().outbox)
    }
}
