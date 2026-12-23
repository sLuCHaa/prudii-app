package com.prudii.mail.mail.smtp

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
import java.util.Base64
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

/** Runs in Robolectric's loader like the other tests with scripted servers: they share one [TestTls]. */
@RunWith(RobolectricTestRunner::class)
class SmtpClientTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val client = SocketSmtpClient(TestTls.clientSockets)

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun server(server: ScriptedSmtpServer) = server.also { closeables += it }

    private fun ScriptedSmtpServer.config(
        auth: SmtpAuth = SmtpAuth.Password("secret"),
        security: MailSecurity = MailSecurity.TLS,
    ) = SmtpConfig("localhost", port, security, "user", auth)

    private fun check(config: SmtpConfig) = runBlocking { withTimeout(20_000) { client.check(config) } }

    private fun awaitGone(server: ScriptedSmtpServer) =
        runBlocking { withTimeout(5_000) { while (server.clientsGone.get() < 1) delay(5) } }

    private fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun refusedText(result: CheckResult) = (result as CheckResult.LoginRefused).reply?.text

    private fun authLines(server: ScriptedSmtpServer) = server.commands.filter { it.startsWith("AUTH") }

    @Test
    fun tls465() {
        val smtp = server(ScriptedSmtpServer())
        assertEquals(CheckResult.Ok, check(smtp.config()))
        awaitGone(smtp)
        assertEquals(listOf("EHLO [127.0.0.1]", "AUTH PLAIN ${b64("\u0000user\u0000secret")}", "QUIT"), smtp.commands.toList())
    }

    @Test
    fun startTls587() {
        val smtp = server(ScriptedSmtpServer(MailSecurity.STARTTLS))
        assertEquals(CheckResult.Ok, check(smtp.config(security = MailSecurity.STARTTLS)))
        awaitGone(smtp)
        assertEquals(listOf("EHLO [127.0.0.1]", "STARTTLS"), smtp.plainCommands.toList())
        assertEquals(
            listOf("EHLO [127.0.0.1]", "STARTTLS", "EHLO [127.0.0.1]", "AUTH PLAIN ${b64("\u0000user\u0000secret")}", "QUIT"),
            smtp.commands.toList(),
        )
        assertTrue(smtp.commands.none { it.startsWith("MAIL") })
    }

    @Test
    fun loginWhenPlainIsNotOffered() {
        val smtp = server(ScriptedSmtpServer(capabilities = listOf("AUTH LOGIN")))
        assertEquals(CheckResult.Ok, check(smtp.config()))
        awaitGone(smtp)
        assertEquals(listOf("EHLO [127.0.0.1]", "AUTH LOGIN", b64("user"), b64("secret"), "QUIT"), smtp.commands.toList())
    }

    @Test
    fun oauthLogin() {
        val smtp = server(ScriptedSmtpServer(capabilities = listOf("AUTH PLAIN XOAUTH2")))
        assertEquals(CheckResult.Ok, check(smtp.config(SmtpAuth.OAuth("tok"))))
        awaitGone(smtp)
        assertEquals(listOf("AUTH XOAUTH2 ${b64("user=user\u0001auth=Bearer tok\u0001\u0001")}"), authLines(smtp))
    }

    @Test
    fun noStartTls() {
        // Not offered: nothing but EHLO goes out.
        val silent = server(ScriptedSmtpServer(MailSecurity.STARTTLS, capabilities = listOf("AUTH PLAIN")))
        assertEquals(
            CheckResult.Failed(ConnectionTrouble.NO_ENCRYPTION),
            check(silent.config(security = MailSecurity.STARTTLS)),
        )
        awaitGone(silent)
        assertTrue(authLines(silent).isEmpty())

        // Offered but refused.
        val refusing = server(ScriptedSmtpServer(MailSecurity.STARTTLS, starttlsReply = "454 no tls"))
        assertEquals(
            CheckResult.Failed(ConnectionTrouble.NO_ENCRYPTION),
            check(refusing.config(security = MailSecurity.STARTTLS)),
        )
        awaitGone(refusing)
        assertTrue(authLines(refusing).isEmpty())
    }

    @Test
    fun textBehindStartTlsIsDropped() {
        // The injected line claims a login method; after TLS the server offers none.
        val smtp = server(
            ScriptedSmtpServer(
                MailSecurity.STARTTLS,
                injected = "250 AUTH PLAIN",
                capabilitiesAfterTls = emptyList(),
            ),
        )
        assertEquals(
            CheckResult.Failed(ConnectionTrouble.SERVER),
            check(smtp.config(security = MailSecurity.STARTTLS)),
        )
        awaitGone(smtp)
        assertTrue(authLines(smtp).isEmpty())
    }

    @Test
    fun refused() {
        for (code in listOf(535, 534)) {
            val smtp = server(ScriptedSmtpServer(authReply = "$code 5.7.8 not accepted"))
            val result = check(smtp.config())
            assertEquals("$code", "5.7.8 not accepted", refusedText(result))
            awaitGone(smtp)
            // PLAIN and LOGIN are offered, still one attempt and nothing else but QUIT.
            assertEquals(1, authLines(smtp).size)
            assertEquals(3, smtp.commands.size)
        }
        for (code in listOf(421, 454)) {
            val smtp = server(ScriptedSmtpServer(authReply = "$code 4.7.0 try later"))
            assertEquals("$code", CheckResult.TryLater, check(smtp.config()))
            awaitGone(smtp)
            assertEquals(1, authLines(smtp).size)
        }
    }

    @Test
    fun oauthRefused() {
        val smtp = server(
            ScriptedSmtpServer(
                capabilities = listOf("AUTH XOAUTH2"),
                oauthChallenge = "334 ${b64("{\"status\":\"401\"}")}",
                authReply = "535 5.7.8 bad token",
            ),
        )
        assertEquals("5.7.8 bad token", refusedText(check(smtp.config(SmtpAuth.OAuth("tok")))))
        awaitGone(smtp)
        assertEquals(1, authLines(smtp).size)
        // The error text is answered with an empty line, then QUIT.
        assertEquals(listOf("", "QUIT"), smtp.commands.takeLast(2))
    }

    @Test
    fun noAuthOffered() {
        val none = server(ScriptedSmtpServer(capabilities = emptyList()))
        assertEquals(CheckResult.Failed(ConnectionTrouble.SERVER), check(none.config()))
        awaitGone(none)
        assertTrue(authLines(none).isEmpty())

        // A token needs XOAUTH2.
        val plainOnly = server(ScriptedSmtpServer(capabilities = listOf("AUTH PLAIN LOGIN")))
        assertEquals(CheckResult.Failed(ConnectionTrouble.SERVER), check(plainOnly.config(SmtpAuth.OAuth("tok"))))
        awaitGone(plainOnly)
        assertTrue(authLines(plainOnly).isEmpty())

        // A password does not go out as a token mechanism only.
        val tokenOnly = server(ScriptedSmtpServer(capabilities = listOf("AUTH XOAUTH2")))
        assertEquals(CheckResult.Failed(ConnectionTrouble.SERVER), check(tokenOnly.config()))
        awaitGone(tokenOnly)
        assertTrue(authLines(tokenOnly).isEmpty())
    }

    @Test
    fun umlauts() {
        val smtp = server(ScriptedSmtpServer())
        val password = "p\u00e4 \u00df\u20ac 1"
        assertEquals(CheckResult.Ok, check(smtp.config(SmtpAuth.Password(password))))
        awaitGone(smtp)
        val line = authLines(smtp).single().removePrefix("AUTH PLAIN ")
        assertEquals("\u0000user\u0000$password", String(Base64.getDecoder().decode(line), Charsets.UTF_8))
    }

    @Test
    fun manyLines() {
        val many = server(ScriptedSmtpServer(capabilities = List(50) { "X-LINE$it" } + "AUTH PLAIN"))
        assertEquals(CheckResult.Ok, check(many.config()))

        val endless = server(ScriptedSmtpServer(floodOnEhlo = true))
        assertEquals(CheckResult.Failed(ConnectionTrouble.SERVER), check(endless.config()))
        awaitGone(endless)
    }

    @Test
    fun valuesAreNotPrinted() {
        val config = SmtpConfig("mail.example.test", 465, MailSecurity.TLS, "me@example.test", SmtpAuth.Password("secret"))
        assertFalse(config.toString().contains("example"))
        assertFalse(SmtpAuth.Password("secret").toString().contains("secret"))
        assertFalse(SmtpAuth.OAuth("tok").toString().contains("tok"))
    }
}
