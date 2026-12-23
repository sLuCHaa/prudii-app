package com.prudii.mail.proto

import com.prudii.mail.account.SaveResult
import com.prudii.mail.account.ServerSettings
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import com.prudii.mail.sync.UNDO_MILLIS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val MINE = IMAP.copy(user = "anna@example.test")

class OutboxBridgeTest : ProtoTestBase() {
    private fun signIn(id: String, server: ServerSettings) =
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn(id, server) })

    private fun draft(accountId: String): Long = runBlocking {
        sync.drafts.create(
            DraftEntity(
                accountId = accountId, kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("to@example.test")), cc = emptyList(), bcc = listOf(Recipient("hidden@example.test")),
                subject = "Betreff", text = "Hallo", quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
    }

    private fun queue(accountId: String): Long =
        (runBlocking { sync.outbox.queue(draft(accountId)) } as QueueMail.Queued).id

    /** What the worker does: one run. */
    private fun run() = runBlocking { sync.outboxRunner.run() }

    private fun items() = runBlocking { sync.outbox.items().first() }

    @Test
    fun undoInTime() {
        addAccount("a", MINE)
        val id = queue("a")

        app.now += 4_000
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertTrue(runBlocking { sync.outbox.undo(id) })
        assertTrue(items().isEmpty())
        assertNotNull(runBlocking { sync.mail.db.draftDao().byId(1) })

        // Once the time is over and the mail has gone out, there is nothing to take back.
        val second = queue("a")
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
        assertFalse(runBlocking { sync.outbox.undo(second) })
        assertNull(runBlocking { sync.outbox.edit(second) })
    }

    @Test
    fun flightMode() {
        addAccount("imap", MINE)
        addAccount("pop", POP3.copy(user = "bert@example.test"))
        signIn("g", GMAIL)
        signIn("o", OUTLOOK)
        val kinds = mapOf("imap" to AccountKind.IMAP, "pop" to AccountKind.POP3, "g" to AccountKind.GMAIL, "o" to AccountKind.OUTLOOK)

        app.server.online = false
        kinds.keys.forEach { id -> repeat(20) { queue(id) } }
        app.now += UNDO_MILLIS + 1_000
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertEquals(80, items().size)

        // The process is killed and starts again; the network is back.
        val restarted = app.createSync()
        app.server.online = true
        app.now += 2 * MIN
        runBlocking { restarted.outboxRunner.run() }

        kinds.values.forEach { kind ->
            val ids = app.server.deliveredOf(kind)
            assertEquals("$kind", 20, ids.size)
            assertEquals("$kind", 20, ids.toSet().size)
        }
        assertEquals(80, app.server.delivered.size)
        assertTrue(runBlocking { restarted.outbox.items().first() }.isEmpty())
    }

    @Test
    fun signedInAgain() {
        addAccount("a", MINE)
        queue("a")
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        app.server.loginOk = false
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertEquals(2, items().size)

        // Signs in again with the same password; the server takes it now.
        app.server.loginOk = true
        assertEquals(SaveResult.SAVED, save("a", MINE))
        run()

        assertEquals(2, app.server.delivered.size)
        assertEquals(2, app.server.delivered.map { it.second }.toSet().size)
        assertTrue(items().isEmpty())
    }

    @Test
    fun wifiOnlyStillSends() {
        addAccount("a", MINE)
        sync.setWifiOnly("a", true)
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
    }
}
