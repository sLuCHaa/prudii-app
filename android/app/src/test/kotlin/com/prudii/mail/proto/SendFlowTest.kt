package com.prudii.mail.proto

import androidx.work.WorkManager
import com.prudii.mail.ComposeBridge
import com.prudii.mail.Undone
import com.prudii.mail.account.ServerSettings
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import com.prudii.mail.sync.OUTBOX_NOW
import com.prudii.mail.sync.UNDO_MILLIS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private val MINE = IMAP.copy(user = "anna@example.test")

@RunWith(RobolectricTestRunner::class)
class SendFlowTest : ProtoTestBase() {
    private val bridge get() = ComposeBridge(app, sync)

    private fun draft(withFile: Boolean = false): Long = runBlocking {
        addAccount("a", MINE)
        val id = sync.drafts.create(
            DraftEntity(
                accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("to@example.test")), cc = emptyList(), bcc = emptyList(),
                subject = "Betreff", text = "Hallo", quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
        if (withFile) assertTrue(sync.drafts.addFile(id, "plan.txt", "text/plain") { it.write("Inhalt".toByteArray()) } is AddResult.Added)
        id
    }

    private fun items() = runBlocking { sync.outbox.items().first() }
    private fun run() = runBlocking { sync.outboxRunner.run() }

    @Test
    fun doubleTap() {
        val id = draft()
        val answers = runBlocking { List(4) { async(Dispatchers.Default) { bridge.send(id) } }.awaitAll() }
        assertEquals(1, answers.count { it is QueueMail.Queued })
        assertEquals(3, answers.count { it == QueueMail.AlreadyQueued })
        assertEquals(1, items().size)
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun undoBringsItBack() {
        val id = draft(withFile = true)
        assertTrue(runBlocking { bridge.send(id) } is QueueMail.Queued)
        app.now += 4_000
        assertEquals(Undone.BACK, runBlocking { bridge.undoSend(id) })

        val back = runBlocking { sync.drafts.draft(id).first() }!!
        assertEquals("to@example.test", back.draft.to.single().address)
        assertEquals("Hallo", back.draft.text)
        assertEquals("plan.txt", back.files.single().name)
        assertTrue(items().isEmpty())
        app.now += 10 * MIN
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertTrue(app.server.texts.isEmpty())
    }

    @Test
    fun undoTooLate() {
        val id = draft()
        runBlocking { bridge.send(id) }
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
        assertEquals(Undone.TOO_LATE, runBlocking { bridge.undoSend(id) })
        // no second draft, nothing sent twice
        assertEquals(1, app.server.delivered.size)
        assertEquals(Undone.TOO_LATE, runBlocking { bridge.undoSend(9999) })
    }

    @Test
    fun leaveAppAfterSend() {
        val id = draft()
        runBlocking { bridge.send(id) }
        // the user leaves at once; the work is already planned and survives the process
        sync.leftApp()
        val planned = WorkManager.getInstance(app).getWorkInfosForUniqueWork(OUTBOX_NOW).get().any { !it.state.isFinished }
        assertTrue("the queue plans the sender at once, after the undo time", planned)
        val restarted = app.createSync()
        app.now += UNDO_MILLIS + 1_000
        runBlocking { restarted.outboxRunner.run() }
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun offlineStaysInTheOutbox() {
        val id = draft()
        app.server.online = false
        runBlocking { bridge.send(id) }
        app.now += UNDO_MILLIS + 1_000
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertEquals(1, items().size)
        assertNotNull(runBlocking { sync.drafts.draft(id).first() })
        app.server.online = true
        app.now += 2 * MIN
        run()
        assertEquals(1, app.server.delivered.size)
    }
}
