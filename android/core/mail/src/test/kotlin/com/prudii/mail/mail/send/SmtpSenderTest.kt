package com.prudii.mail.mail.send

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.smtp.ScriptedSmtpServer
import com.prudii.mail.mail.smtp.SmtpAuth
import com.prudii.mail.mail.smtp.SmtpConfig
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmtpSenderTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    @After
    fun clean() {
        closeables.forEach { it.close() }
        files.forEach { it.delete() }
    }

    private fun server(server: ScriptedSmtpServer) = server.also { closeables += it }

    private fun config(server: ScriptedSmtpServer, auth: SmtpAuth = SmtpAuth.Password("secret")) =
        SmtpConfig("localhost", server.port, MailSecurity.TLS, "user", auth)

    private fun sender(
        server: ScriptedSmtpServer,
        finalMillis: Int = 5_000,
        readMillis: Int = 5_000,
        login: suspend (String) -> SmtpConfig? = { config(server) },
    ) = SmtpSender(login, TestTls.clientSockets, 5_000, readMillis, finalMillis)

    private fun mail(
        text: String = "Subject: x\r\n\r\nhello\r\n",
        recipients: List<String> = listOf("a@example.test"),
        bcc: List<String> = emptyList(),
    ): OutgoingMail {
        val file = File.createTempFile("mail", ".eml").also { files += it }
        file.writeText(text)
        return OutgoingMail("acc", "<1@example.test>", "me@example.test", recipients, bcc, file, emptyList(), {}, null, false)
    }

    private class Steps(val onHandOver: suspend () -> Unit = {}) : SendSteps {
        val handedOver = AtomicInteger()
        override suspend fun remote(id: String?, ready: Boolean) {}
        override suspend fun handOver() {
            handedOver.incrementAndGet()
            onHandOver()
        }
    }

    private fun send(sender: SmtpSender, mail: OutgoingMail, steps: Steps = Steps()) =
        runBlocking { withTimeout(30_000) { sender.send(mail, mail.messageId, steps) } }

    @Test
    fun sends() {
        val smtp = server(ScriptedSmtpServer())
        val steps = Steps()
        assertEquals(SendResult.Sent, send(sender(smtp), mail(), steps))
        assertEquals(1, steps.handedOver.get())
        assertEquals(listOf("Subject: x\r\n\r\nhello\r\n"), smtp.mails.toList())
        assertEquals("QUIT", smtp.commands.last())
    }

    @Test
    fun cutEverywhere() {
        // EHLO, AUTH, MAIL, RCPT, DATA
        for (cut in 1..5) {
            val smtp = server(ScriptedSmtpServer(cutAfterCommands = cut))
            val steps = Steps()
            assertEquals("cut $cut", SendResult.Later(false), send(sender(smtp), mail(), steps))
            assertTrue(smtp.mails.isEmpty())
            assertFalse(smtp.dotSeen)
            assertEquals(0, steps.handedOver.get())
        }
        val inData = server(ScriptedSmtpServer(cutInData = true))
        val steps = Steps()
        // So large that the client is still writing when the server leaves.
        val big = "Subject: x\r\n\r\n" + "0123456789abcdef".repeat(4).plus("\r\n").repeat(100_000)
        assertEquals(SendResult.Later(false), send(sender(inData), mail(text = big), steps))
        assertTrue(inData.mails.isEmpty())
        assertFalse(inData.dotSeen)
        assertEquals(0, steps.handedOver.get())
        val afterDot = server(ScriptedSmtpServer(cutAfterDot = true))
        assertEquals(SendResult.Unclear, send(sender(afterDot), mail()))
        assertTrue(afterDot.mails.isEmpty())
    }

    @Test
    fun silenceAfterTheDotIsUnclear() {
        val smtp = server(ScriptedSmtpServer(silentAfterDot = true))
        assertEquals(SendResult.Unclear, send(sender(smtp, finalMillis = 500), mail()))
    }

    @Test
    fun markBeforeDot() {
        val smtp = server(ScriptedSmtpServer())
        var seenInHandOver: Boolean? = null
        val steps = Steps {
            delay(300)
            seenInHandOver = smtp.dotSeen
        }
        assertEquals(SendResult.Sent, send(sender(smtp), mail(), steps))
        assertEquals(false, seenInHandOver)
        assertTrue(smtp.dotSeen)

        val other = server(ScriptedSmtpServer())
        val failing = Steps { throw java.io.IOException("disk") }
        assertEquals(SendResult.Later(false), send(sender(other), mail(), failing))
        runBlocking { delay(300) }
        assertFalse(other.dotSeen)
        assertTrue(other.mails.isEmpty())
    }

    @Test
    fun cancelled() {
        val smtp = server(ScriptedSmtpServer())
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val steps = Steps {
            entered.complete(Unit)
            delay(60_000)
        }
        var thrown: Throwable? = null
        runBlocking {
            val job = async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    sender(smtp).send(mail(), "<1@example.test>", steps)
                } catch (e: Throwable) {
                    thrown = e
                    throw e
                }
            }
            withTimeout(10_000) { entered.await() }
            job.cancelAndJoin()
        }
        assertTrue(thrown is CancellationException)
        runBlocking { delay(300) }
        assertFalse(smtp.dotSeen)
        assertTrue(smtp.mails.isEmpty())

        // After the dot, the caller still gets the answer "unclear".
        val silent = server(ScriptedSmtpServer(silentAfterDot = true))
        var returned: SendResult? = null
        runBlocking {
            val job = async {
                returned = sender(silent, finalMillis = 60_000).send(mail(), "<1@example.test>", Steps())
            }
            withTimeout(10_000) { while (!silent.dotSeen) delay(5) }
            job.cancelAndJoin()
        }
        assertEquals(SendResult.Unclear, returned)
    }

    @Test
    fun answers() {
        fun with(vararg answer: Pair<String, String>, finalReply: String = "250 ok", capabilities: List<String>? = null): Pair<SendResult, ScriptedSmtpServer> {
            val map = answer.toMap()
            val smtp = server(
                ScriptedSmtpServer(
                    finalReply = finalReply,
                    answers = { line -> map.entries.firstOrNull { line.startsWith(it.key) }?.value },
                    capabilities = capabilities ?: listOf("AUTH PLAIN LOGIN"),
                ),
            )
            return send(sender(smtp), mail(text = "Subject: x\r\n\r\n${"y".repeat(100)}\r\n")) to smtp
        }
        assertEquals(SendResult.Sent, with(finalReply = "250 ok").first)
        assertEquals(SendResult.Later(false), with(finalReply = "451 try later").first)
        assertEquals(SendResult.Refused(OutboxReason.TOO_LARGE), with(finalReply = "552 big").first)
        assertEquals(SendResult.Refused(OutboxReason.TOO_LARGE), with(finalReply = "523 big").first)
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), with(finalReply = "550 no").first)
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), with(finalReply = "553 no").first)
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), with(finalReply = "554 spam").first)
        assertEquals(SendResult.Unclear, with(finalReply = "garbage").first)
        assertEquals(SendResult.Unclear, with(finalReply = "150 odd").first)
        assertEquals(SendResult.Unclear, with(finalReply = "354 odd").first)
        val (needsLogin, loginServer) = with("AUTH" to "535 bad")
        assertEquals(SendResult.NeedsLogin, needsLogin)
        assertEquals(1, loginServer.commands.count { it.startsWith("AUTH") })
        assertTrue(loginServer.commands.none { it.startsWith("MAIL") })
        // Any 5xx for a recipient is "recipient", also 552 and 523; only the answer after the dot means "too large".
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), with("RCPT" to "552 full").first)
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), with("RCPT" to "523 big").first)
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), with("RCPT" to "554 no").first)
        assertEquals(SendResult.Later(false), with("AUTH" to "454 busy").first)
        assertEquals(SendResult.Later(false), with("MAIL" to "451 busy").first)
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), with("MAIL" to "550 no").first)
        assertEquals(SendResult.Later(false), with("RCPT" to "451 busy").first)
        assertEquals(SendResult.Later(false), with("DATA" to "451 busy").first)
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), with("DATA" to "554 no").first)

        // SIZE: no MAIL FROM at all.
        val (tooBig, smtp) = with(capabilities = listOf("AUTH PLAIN LOGIN", "SIZE 50"))
        assertEquals(SendResult.Refused(OutboxReason.TOO_LARGE), tooBig)
        assertTrue(smtp.commands.none { it.startsWith("MAIL") })
        val (fits, _) = with(capabilities = listOf("AUTH PLAIN LOGIN", "SIZE 5000"))
        assertEquals(SendResult.Sent, fits)
        val (unlimited, _) = with(capabilities = listOf("AUTH PLAIN LOGIN", "SIZE 0"))
        assertEquals(SendResult.Sent, unlimited)
    }

    @Test
    fun everyFinalNoToTheLoginNeedsLogin() {
        for (reply in listOf("550 no", "554 5.7.8 no", "500 no")) {
            val smtp = server(ScriptedSmtpServer(answers = { if (it.startsWith("AUTH")) reply else null }))
            assertEquals(reply, SendResult.NeedsLogin, send(sender(smtp), mail()))
            assertEquals(1, smtp.commands.count { it.startsWith("AUTH") })
        }
        // The same number in the greeting says nothing about the login.
        assertEquals(SendResult.Later(false), send(sender(server(ScriptedSmtpServer(greeting = "554 not now"))), mail()))
    }

    @Test
    fun aRefusalCountsEvenIfTheServerHangsUp() {
        for ((stage, reason) in listOf("RCPT" to OutboxReason.RECIPIENT, "DATA" to OutboxReason.REJECTED)) {
            val smtp = server(ScriptedSmtpServer(cutOnReset = true, answers = { if (it.startsWith(stage)) "554 no" else null }))
            assertEquals(stage, SendResult.Refused(reason), send(sender(smtp), mail()))
        }
    }

    @Test
    fun aDrippingAnswerEndsAsUnclear() {
        val smtp = server(ScriptedSmtpServer(dripAfterDot = 200))
        val start = System.nanoTime()
        assertEquals(SendResult.Unclear, send(sender(smtp, finalMillis = 500), mail()))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 8_000)
    }

    @Test
    fun theKnownAnswerDoesNotWaitLongForQuit() {
        val smtp = server(ScriptedSmtpServer(stallOnQuit = true))
        val start = System.nanoTime()
        assertEquals(SendResult.Sent, send(sender(smtp, readMillis = 20_000), mail()))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 12_000)
    }

    @Test
    fun troubleWithTheStoredLoginIsNoThrow() {
        val smtp = server(ScriptedSmtpServer())
        fun with(e: Exception) = send(sender(smtp, login = { throw e }), mail())
        assertEquals(SendResult.Later(false), with(IllegalStateException("x")))
        assertEquals(SendResult.Later(true), with(ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE)))
        assertEquals(SendResult.Later(false), with(ImapUnavailableException("x", ConnectionTrouble.SERVER)))
        assertEquals(SendResult.NeedsLogin, with(ImapLoginException()))
        assertTrue(smtp.commands.isEmpty())
    }

    @Test
    fun aConnectionThatNeverComesIsOffline() {
        // An address for documentation only: nobody answers there.
        val sender = SmtpSender({ SmtpConfig("192.0.2.1", 465, MailSecurity.TLS, "u", SmtpAuth.Password("p")) }, TestTls.clientSockets, 300, 2_000, 2_000)
        assertEquals(SendResult.Later(true), send(sender, mail()))
    }

    @Test
    fun aRefusedTokenIsReportedBeforeTheNextOne() {
        val old = java.util.Base64.getEncoder().encodeToString("user=user\u0001auth=Bearer old\u0001\u0001".toByteArray())
        val smtp = server(ScriptedSmtpServer(capabilities = listOf("AUTH XOAUTH2"), answers = { if (it == "AUTH XOAUTH2 $old") "535 no" else null }))
        // Like the real provider: the same token again and again until it is told.
        var token = "old"
        val sender = SmtpSender(
            { config(smtp, SmtpAuth.OAuth(token)) }, TestTls.clientSockets, 5_000, 5_000, 5_000, refused = { token = "fresh" },
        )
        assertEquals(SendResult.Sent, send(sender, mail()))
    }

    @Test
    fun noServerConfig() {
        val smtp = server(ScriptedSmtpServer())
        assertEquals(SendResult.Refused(OutboxReason.NO_SERVER), send(sender(smtp, login = { null }), mail()))
        assertTrue(smtp.commands.isEmpty())
    }

    @Test
    fun noServerWinsOverBadAddresses() {
        val smtp = server(ScriptedSmtpServer())
        val bad = mail(recipients = listOf("bad address"))
        assertEquals(SendResult.Refused(OutboxReason.NO_SERVER), send(sender(smtp, login = { null }), bad))
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), send(sender(smtp), bad))
        assertTrue(smtp.commands.isEmpty())
    }

    @Test
    fun theAnswerSurvivesQuit() {
        for (server in listOf(ScriptedSmtpServer(cutOnQuit = true), ScriptedSmtpServer(stallOnQuit = true))) {
            closeables += server
            assertEquals(SendResult.Sent, send(sender(server, readMillis = 500), mail()))
            assertEquals(1, server.mails.size)
        }
        // Cancelled while QUIT is waiting: the caller still gets the answer.
        val stalled = server(ScriptedSmtpServer(stallOnQuit = true))
        var returned: SendResult? = null
        runBlocking {
            val job = async { returned = sender(stalled, readMillis = 20_000).send(mail(), "<1@example.test>", Steps()) }
            withTimeout(10_000) { while (stalled.commands.none { it == "QUIT" }) delay(5) }
            job.cancelAndJoin()
        }
        assertEquals(SendResult.Sent, returned)
    }

    @Test
    fun readingNeverQuotesTheServer() {
        val secret = "leak@example.test"
        for (line in listOf("garbage $secret", "2$secret", "250-${"x".repeat(5_000)} $secret")) {
            java.net.ServerSocket(0).use { listener ->
                val thread = kotlin.concurrent.thread {
                    listener.accept().use { it.getOutputStream().apply { write("$line\r\n".toByteArray()); flush() }; Thread.sleep(300) }
                }
                java.net.Socket("localhost", listener.localPort).use { socket ->
                    val e = runCatching { com.prudii.mail.mail.smtp.SmtpWire(socket).reply() }.exceptionOrNull()
                    assertTrue(e is com.prudii.mail.mail.smtp.SmtpUnavailableException)
                    assertFalse(e!!.toString().contains(secret))
                    assertFalse(generateSequence(e) { it.cause }.any { it.message.orEmpty().contains(secret) })
                }
                thread.join()
            }
        }
    }

    @Test
    fun noConnectionIsOffline() {
        val smtp = ScriptedSmtpServer()
        val port = smtp.port
        smtp.close()
        val sender = SmtpSender({ SmtpConfig("localhost", port, MailSecurity.TLS, "u", SmtpAuth.Password("p")) }, TestTls.clientSockets, 2_000, 2_000, 2_000)
        assertEquals(SendResult.Later(true), send(sender, mail()))
    }

    @Test
    fun oauthIsRenewedOnce() {
        // The XOAUTH2 line carries the base64 of the token.
        val old = java.util.Base64.getEncoder().encodeToString("user=user\u0001auth=Bearer old\u0001\u0001".toByteArray())
        val fresh = java.util.Base64.getEncoder().encodeToString("user=user\u0001auth=Bearer fresh\u0001\u0001".toByteArray())
        val server2 = server(
            ScriptedSmtpServer(
                capabilities = listOf("AUTH XOAUTH2"),
                answers = { if (it == "AUTH XOAUTH2 $old") "535 expired" else null },
            ),
        )
        val tokens = AtomicInteger()
        val sender = SmtpSender(
            { config(server2, SmtpAuth.OAuth(if (tokens.getAndIncrement() == 0) "old" else "fresh")) },
            TestTls.clientSockets, 5_000, 5_000, 5_000,
        )
        assertEquals(SendResult.Sent, send(sender, mail()))
        assertEquals(2, server2.commands.count { it.startsWith("AUTH XOAUTH2") })
        assertTrue(server2.commands.contains("AUTH XOAUTH2 $fresh"))
    }

    @Test
    fun oneBadRecipient() {
        val smtp = server(ScriptedSmtpServer(answers = { if (it.startsWith("RCPT TO:<b@")) "550 no such user" else null }))
        val mail = mail(recipients = listOf("a@example.test", "b@example.test", "c@example.test"))
        assertEquals(SendResult.Refused(OutboxReason.RECIPIENT), send(sender(smtp), mail))
        assertTrue(smtp.commands.none { it == "DATA" })
        assertTrue(smtp.commands.contains("RSET"))
        assertTrue(smtp.mails.isEmpty())
    }

    @Test
    fun dots() {
        val text = "Subject: x\r\n\r\n.\r\n..x\r\n.hidden\r\nplain\r\n"
        val smtp = server(ScriptedSmtpServer())
        assertEquals(SendResult.Sent, send(sender(smtp), mail(text = text)))
        assertEquals(listOf(text), smtp.mails.toList())
    }

    @Test
    fun missingLastLineBreak() {
        val smtp = server(ScriptedSmtpServer())
        assertEquals(SendResult.Sent, send(sender(smtp), mail(text = "Subject: x\r\n\r\nend")))
        assertEquals(listOf("Subject: x\r\n\r\nend\r\n"), smtp.mails.toList())
    }

    @Test
    fun envelope() {
        val smtp = server(ScriptedSmtpServer())
        val mail = mail(
            recipients = listOf("a@example.test", "A@example.test", "b@example.test", "hidden@example.test"),
            bcc = listOf("hidden@example.test"),
        )
        assertEquals(SendResult.Sent, send(sender(smtp), mail))
        assertEquals(
            listOf("RCPT TO:<a@example.test>", "RCPT TO:<b@example.test>", "RCPT TO:<hidden@example.test>"),
            smtp.commands.filter { it.startsWith("RCPT") },
        )
        assertEquals(listOf("MAIL FROM:<me@example.test>"), smtp.commands.filter { it.startsWith("MAIL") })
        assertFalse(smtp.mails.single().contains("hidden@"))
    }

    @Test
    fun noSecretsInErrors() {
        val secret = "leak@example.test"
        val replies = listOf("550 $secret unknown", "451 $secret busy", "554 $secret", "garbage $secret")
        for (reply in replies) {
            for (stage in listOf("AUTH", "MAIL", "RCPT", "DATA", "FINAL")) {
                val smtp = server(
                    ScriptedSmtpServer(
                        finalReply = if (stage == "FINAL") reply else "250 ok",
                        answers = { if (stage != "FINAL" && it.startsWith(stage)) reply else null },
                    ),
                )
                val outcome = runCatching { send(sender(smtp), mail()) }
                assertFalse(outcome.toString().contains(secret))
                outcome.exceptionOrNull()?.let { e ->
                    var current: Throwable? = e
                    while (current != null) {
                        assertFalse(current.message.orEmpty().contains(secret))
                        current = current.cause
                    }
                }
            }
        }
    }

    @Test
    fun mailIsRedacted() {
        val text = mail(recipients = listOf("secret@example.test")).toString()
        assertEquals("OutgoingMail(redacted)", text)
    }
}
