package com.prudii.mail.proto

import androidx.work.WorkManager
import com.prudii.mail.account.SaveResult
import com.prudii.mail.accounts.ServerDraft
import com.prudii.mail.accounts.SetupResult
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.sync.OUTBOX_NOW
import com.prudii.mail.sync.SyncTrigger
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
        assertEquals(SetupResult.Done, runBlocking { sync.setup.signInAgain("a", PASSWORD) })
        assertTrue(outboxWorkWaiting())
        run()

        assertEquals(2, app.server.delivered.size)
        assertEquals(2, app.server.delivered.map { it.second }.toSet().size)
        assertTrue(items().isEmpty())
    }

    @Test
    fun outgoingServerChangedReleasesTheQueue() {
        addAccount("a", MINE)
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        app.server.loginOk = false
        run()
        assertEquals(1, items().size)

        // Only the outgoing server changes: no new fetch, but the mail may go on.
        app.server.loginOk = true
        val smtp = ServerDraft("smtp.example.test", 587, MailSecurity.STARTTLS)
        val result = runBlocking {
            sync.setup.changeServers("a", MINE.user, ServerDraft(MINE.host, MINE.port, MINE.security), smtp, PASSWORD, true)
        }
        assertEquals(SetupResult.Done, result)
        run()

        assertEquals(1, app.server.delivered.size)
        assertTrue(items().isEmpty())
    }

    @Test
    fun startWakesTheSender() {
        addAccount("a", MINE)
        WorkManager.getInstance(app).cancelAllWork().result.get()
        assertFalse(outboxWorkWaiting())

        // A mail that a dead process left in SENDING is only recovered by a run.
        app.createSync()
        assertTrue(outboxWorkWaiting())
    }

    @Test
    fun fetchWakesTheSender() {
        addAccount("a", MINE)
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        WorkManager.getInstance(app).cancelAllWork().result.get()
        assertFalse(outboxWorkWaiting())

        runBlocking { sync.core.runner.runAccounts(setOf("a"), SyncTrigger.SERVICE) }
        assertTrue(outboxWorkWaiting())
    }

    @Test
    fun htmlQuoteAndAddressOnlyInFrom() {
        addAccount("a", MINE)
        val id = runBlocking {
            sync.drafts.create(
                DraftEntity(
                    accountId = "a", kind = DraftKind.REPLY, originalId = null, inReplyTo = null, references = emptyList(),
                    to = listOf(Recipient("to@example.test")), cc = emptyList(), bcc = emptyList(),
                    subject = "Betreff", text = "Hallo", quoteText = "altes", quoteHtml = "<p>altes-html</p>",
                    createdAt = 0, updatedAt = 0,
                ),
            )
        }
        runBlocking { sync.outbox.queue(id) }
        app.now += UNDO_MILLIS + 1_000
        run()

        val sent = app.server.texts.single()
        assertTrue(sent, sent.contains("text/html"))
        assertTrue(sent, sent.contains("altes-html"))
        assertTrue(sent, Regex("(?m)^From: <?anna@example\\.test>?\\s*$").containsMatchIn(sent))
    }

    @Test
    fun undo_delay_is_used() {
        addAccount("a", MINE)
        sync.settings.undoSendSeconds = 15
        val id = queue("a")

        // Longer than the old five seconds, shorter than the chosen fifteen.
        app.now += 10_000
        run()
        assertTrue(app.server.delivered.isEmpty())
        assertTrue(runBlocking { sync.outbox.undo(id) })

        sync.settings.undoSendSeconds = 3
        queue("a")
        app.now += 4_000
        run()
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun zero_delay_sends_at_once() {
        addAccount("a", MINE)
        sync.settings.undoSendSeconds = 0
        queue("a")
        run()
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun undo_bar_wait_is_the_wait_queue_used() {
        addAccount("a", MINE)
        sync.settings.undoSendSeconds = 15
        val first = draft("a")
        runBlocking { sync.outbox.queue(first) }
        // A later change of the setting does not change what the bar of this mail shows.
        sync.settings.undoSendSeconds = 3
        assertEquals(15_000L, sync.outbox.takeDelay(first))
        assertNull(sync.outbox.takeDelay(first))
    }

    @Test
    fun zero_wait_gives_no_undo_bar() {
        addAccount("a", MINE)
        sync.settings.undoSendSeconds = 0
        val id = draft("a")
        runBlocking { sync.outbox.queue(id) }
        // MainActivity shows the bar only for a wait above 0.
        assertEquals(0L, sync.outbox.takeDelay(id))
    }

    @Test
    fun font_is_fixed_when_queued() {
        addAccount("a", MINE)
        sync.settings.composeFont = com.prudii.mail.ui.ComposeFont.GEORGIA
        sync.settings.composeSizePt = 14
        queue("a")
        // Changed while the mail waits.
        sync.settings.composeFont = com.prudii.mail.ui.ComposeFont.COURIER
        sync.settings.composeSizePt = 10
        app.now += UNDO_MILLIS + 1_000
        run()
        val sent = app.server.texts.single()
        assertTrue(sent, sent.contains("font-size:14pt"))
        assertTrue(sent, sent.contains("Georgia"))
        assertFalse(sent, sent.contains("Courier"))
    }

    @Test
    fun font_makes_html_with_text_part() {
        addAccount("a", MINE)
        // The default font and size: a plain mail, no HTML.
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        run()
        assertFalse(app.server.texts.single().contains("text/html"))

        sync.settings.composeFont = com.prudii.mail.ui.ComposeFont.GEORGIA
        sync.settings.composeSizePt = 14
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        run()
        val sent = app.server.texts.last()
        assertTrue(sent, sent.contains("text/html"))
        assertTrue(sent, sent.contains("text/plain"))
        assertTrue(sent, sent.contains("font-size:14pt"))
        assertTrue(sent, sent.contains("Georgia"))
    }

    @Test
    fun gonePartsGiveATypedAnswer() {
        addAccount("a", MINE)
        val id = draft("a")
        runBlocking { sync.mail.db.draftDao().delete(id) }
        assertEquals(QueueMail.DraftGone, runBlocking { sync.outbox.queue(id) })
    }

    private fun outboxWorkWaiting() =
        WorkManager.getInstance(app).getWorkInfosForUniqueWork(OUTBOX_NOW).get().any { !it.state.isFinished }

    @Test
    fun wifiOnlyStillSends() {
        addAccount("a", MINE)
        sync.setWifiOnly("a", true)
        queue("a")
        app.now += UNDO_MILLIS + 1_000
        run()
        assertEquals(1, app.server.delivered.size)
    }

    // ---- HTML signature ----

    private val tinyPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="

    private var accountAdded = false

    private fun draftWith(quoteText: String?, quoteHtml: String?, signature: String?): Long = runBlocking {
        if (!accountAdded) { addAccount("a", MINE); accountAdded = true }
        val id = sync.drafts.create(
            DraftEntity(
                accountId = "a", kind = DraftKind.NEW, originalId = null, inReplyTo = null, references = emptyList(),
                to = listOf(Recipient("to@example.test")), cc = emptyList(), bcc = emptyList(),
                subject = "Betreff", text = "Hallo", quoteText = quoteText, quoteHtml = quoteHtml, createdAt = 0, updatedAt = 0,
            ),
        )
        if (signature != null) assertTrue(sync.drafts.setSignatureHtml(id, signature))
        id
    }

    /** Queues the draft, lets it go out and gives the mail as the server got it; quoted-printable soft breaks and "=3D" undone. */
    private fun sent(draftId: Long): String {
        assertTrue(runBlocking { sync.outbox.queue(draftId) } is QueueMail.Queued)
        app.now += UNDO_MILLIS + 1_000
        run()
        return app.server.sources.last().replace("=\r\n", "").replace("=3D", "=").replace("=20\r\n", " \r\n")
    }

    @Test
    fun html_signature_without_quote_sends_html_and_text() {
        val raw = sent(draftWith(null, null, "<p><b>Sig-Zeile</b></p>"))
        assertTrue(raw.contains("multipart/alternative"))
        val text = raw.substringAfter("text/plain").substringBefore("text/html")
        assertTrue(text.contains("Hallo"))
        assertTrue(text.contains("Sig-Zeile"))
        assertFalse(text.contains("<b>"))
        val html = raw.substringAfter("text/html")
        assertTrue(html.contains("Hallo"))
        assertTrue(html.contains("<b>Sig-Zeile</b>"))
    }

    @Test
    fun signature_stands_above_quote() {
        val raw = sent(draftWith("Zitat-Text", "<blockquote>Zitat-Html</blockquote>", "<p>Sig-Zeile</p>"))
        val text = raw.substringAfter("text/plain").substringBefore("text/html")
        assertTrue(text.indexOf("Hallo") < text.indexOf("Sig-Zeile"))
        assertTrue(text.indexOf("Sig-Zeile") < text.indexOf("Zitat-Text"))
        val html = raw.substringAfter("text/html")
        assertTrue(html.indexOf("Hallo") < html.indexOf("Sig-Zeile"))
        assertTrue(html.indexOf("Sig-Zeile") < html.indexOf("Zitat-Html"))
    }

    @Test
    fun text_quote_goes_into_html_below_signature() {
        val raw = sent(draftWith("Zitat-Text <x>", null, "<p>Sig-Zeile</p>"))
        val html = raw.substringAfter("text/html")
        assertTrue(html.contains("Zitat-Text &lt;x&gt;"))
        assertTrue(html.indexOf("Sig-Zeile") < html.indexOf("Zitat-Text"))
    }

    @Test
    fun data_image_jpg_is_jpeg() {
        val raw = sent(draftWith(null, null, "<p>Sig</p><img src=\"data:image/jpg;base64,$tinyPng\">"))
        assertTrue(raw.contains("Content-Type: image/jpeg"))
        assertFalse(raw.contains("data:image"))
    }

    @Test
    fun data_image_becomes_cid_part_once() {
        val img = "<img src=\"data:image/png;base64,$tinyPng\">"
        val raw = sent(draftWith(null, null, "<p>Sig-Zeile</p>$img<p>und nochmal</p>$img"))
        val bytes = java.util.Base64.getDecoder().decode(tinyPng)
        val hex = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }
        val cid = "$hex@prudii"
        assertEquals(1, Regex("Content-ID: <" + Regex.escape(cid) + ">").findAll(raw).count())
        assertEquals(2, Regex("cid:" + Regex.escape(cid)).findAll(raw).count())
        assertFalse(raw.contains("data:image"))
        assertTrue(raw.contains("multipart/related"))
    }

    @Test
    fun text_only_mail_stays_text_only() {
        val plain = sent(draftWith(null, null, null))
        assertFalse(plain.contains("text/html"))
        assertFalse(plain.contains("multipart"))
        // "Left out for this mail" is the same as none.
        val left = sent(draftWith(null, null, ""))
        assertFalse(left.contains("text/html"))
    }

    @Test
    fun signatureHasTheDividerOfTheDesktop() {
        val raw = sent(draftWith(null, null, "<p>Sig-Zeile</p>"))
        val html = raw.substringAfter("text/html")
        assertTrue(html.contains("data-prudii-divider"))
        assertTrue(html.contains("width=\"48\" height=\"2\" bgcolor=\"#B4522E\""))
        assertTrue(html.indexOf("data-prudii-divider") < html.indexOf("Sig-Zeile"))
        assertTrue(html.indexOf("Hallo") < html.indexOf("data-prudii-divider"))
    }

    @Test
    fun noSecondDivider() {
        val own = "<table data-prudii-divider><tr><td>&nbsp;</td></tr></table><p>Sig-Zeile</p>"
        val html = sent(draftWith(null, null, own)).substringAfter("text/html")
        assertEquals(1, Regex("data-prudii-divider").findAll(html).count())
    }

    @Test
    fun textPartHasTheDelimiter() {
        val raw = sent(draftWith("Zitat-Text", null, "<p>Sig-Zeile</p>"))
        val text = raw.substringAfter("text/plain").substringBefore("text/html")
        assertTrue(text.contains("Hallo\r\n\r\n-- \r\nSig-Zeile"))
        assertTrue(text.indexOf("-- ") < text.indexOf("Zitat-Text"))
    }

    @Test
    fun noSignatureNoDivider() {
        val none = sent(draftWith(null, null, null))
        assertFalse(none.contains("-- "))
        assertFalse(none.contains("data-prudii-divider"))
        val left = sent(draftWith("Zitat-Text", null, ""))
        assertFalse(left.contains("data-prudii-divider"))
        assertFalse(left.contains("\r\n-- \r\n"))
    }
}
