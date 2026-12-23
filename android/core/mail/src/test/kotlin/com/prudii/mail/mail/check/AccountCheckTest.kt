package com.prudii.mail.mail.check

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapTimeouts
import com.prudii.mail.mail.imap.ScriptedImapServer
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.forFetch
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3UnavailableException
import com.prudii.mail.mail.pop3.ScriptedPop3Server
import com.prudii.mail.mail.pop3.SocketPop3Client
import com.prudii.mail.mail.smtp.SocketSmtpClient
import java.net.ServerSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs in Robolectric's loader like the other tests with scripted servers: they share one [TestTls]. */
@RunWith(RobolectricTestRunner::class)
class AccountCheckTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val check = checkWith(TestTls.clientSockets)

    private fun checkWith(tls: SSLSocketFactory) =
        AccountCheck(AngusImapClient(tls, ImapTimeouts()) { System.nanoTime() / 1_000_000 }, SocketPop3Client(tls), SocketSmtpClient(tls))

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun imapServer(server: ScriptedImapServer) = server.also { closeables += it }

    private fun pop3Server(server: ScriptedPop3Server) = server.also { closeables += it }

    private fun ScriptedImapServer.config(host: String = "localhost") =
        ImapConfig(host, port, "user", ImapAuth.Password("secret"))

    private fun ScriptedPop3Server.config(security: MailSecurity = MailSecurity.TLS, host: String = "localhost") =
        Pop3Config(host, port, security, "user", "secret")

    private fun incoming(config: ImapConfig, with: AccountCheck = check) =
        runBlocking { withTimeout(20_000) { with.incoming(config) } }

    private fun incoming(config: Pop3Config, with: AccountCheck = check) =
        runBlocking { withTimeout(20_000) { with.incoming(config) } }

    private fun awaitUntil(condition: () -> Boolean) =
        runBlocking { withTimeout(5_000) { while (!condition()) delay(5) } }

    private fun refusedText(result: CheckResult) = (result as CheckResult.LoginRefused).reply?.text

    @Test
    fun goodLogin() {
        val imap = imapServer(ScriptedImapServer())
        assertEquals(CheckResult.Ok, incoming(imap.config()))
        awaitUntil { imap.clientsGone.get() == 1 }
        val allowed = Regex("^\\S+ (CAPABILITY|AUTHENTICATE|LOGIN|STATUS|LOGOUT)\\b.*")
        assertTrue(imap.commands.toString(), imap.commands.all { allowed.matches(it) || !it.contains(' ') || it.startsWith("+") })
        assertTrue(imap.commands.none { "STORE" in it || "EXPUNGE" in it || "FETCH" in it || "DELETE" in it })

        for (security in MailSecurity.entries) {
            val pop3 = pop3Server(ScriptedPop3Server(security))
            assertEquals(security.name, CheckResult.Ok, incoming(pop3.config(security)))
            awaitUntil { pop3.clientsGone.get() == pop3.connections }
            val seen = pop3.commands.map { it.substringBefore(' ') }.toSet()
            assertTrue(seen.toString(), seen.all { it in setOf("STLS", "USER", "PASS", "CAPA", "UIDL", "QUIT") })
        }
    }

    @Test
    fun wrongPassword() {
        val imap = imapServer(ScriptedImapServer(loginReply = "NO [AUTHENTICATIONFAILED] Authentication failed"))
        assertEquals("Authentication failed", refusedText(incoming(imap.config())))
        assertEquals(1, imap.connections)
        assertEquals(1, imap.commands.count { " LOGIN" in it || " AUTHENTICATE" in it })

        val pop3 = pop3Server(ScriptedPop3Server(passReply = "-ERR Authentication failed"))
        assertEquals("Authentication failed", refusedText(incoming(pop3.config())))
        assertEquals(1, pop3.connections)
        assertEquals(1, pop3.commands.count { it.startsWith("USER") })
        assertEquals(1, pop3.commands.count { it.startsWith("PASS") })
    }

    @Test
    fun replyIsCleaned() {
        val raw = "a\u0000b\r\n\t" + "x".repeat(500) + "\u0007"
        val reply = ServerReply.of(raw)!!
        assertEquals(200, reply.text.length)
        assertTrue(reply.text.none { it.isISOControl() })
        assertNull(ServerReply.of(null))
        assertNull(ServerReply.of(" \r\n\u0000"))

        val secret = "Authentication failed for private-name"
        val shown = ServerReply.of(secret)!!
        val result = CheckResult.LoginRefused(shown)
        val exception = ImapLoginException(shown)
        for (text in listOf(shown.toString(), result.toString(), exception.toString(), exception.message.orEmpty(), Pop3Listing.NeedsLogin(shown).toString())) {
            assertFalse(text, "private-name" in text)
            assertFalse(text, "Authentication" in text)
        }
    }

    @Test
    fun hostNotFound() {
        val host = "unknown.example.test"
        assertEquals(CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND), incoming(ImapConfig(host, 993, "user", ImapAuth.Password("secret"))))
        assertEquals(CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND), incoming(Pop3Config(host, 995, MailSecurity.TLS, "user", "secret")))
    }

    @Test
    fun connectionTrouble() {
        val closedPort = ServerSocket(0).use { it.localPort }
        assertEquals(
            CheckResult.Failed(ConnectionTrouble.UNREACHABLE),
            incoming(ImapConfig("localhost", closedPort, "user", ImapAuth.Password("secret"))),
        )
        assertEquals(
            CheckResult.Failed(ConnectionTrouble.UNREACHABLE),
            incoming(Pop3Config("localhost", closedPort, MailSecurity.TLS, "user", "secret")),
        )

        val systemTrust = checkWith(SSLSocketFactory.getDefault() as SSLSocketFactory)
        val imap = imapServer(ScriptedImapServer())
        assertEquals(CheckResult.Failed(ConnectionTrouble.INSECURE), incoming(imap.config(), systemTrust))
        val pop3 = pop3Server(ScriptedPop3Server())
        assertEquals(CheckResult.Failed(ConnectionTrouble.INSECURE), incoming(pop3.config(), systemTrust))
        assertTrue(imap.commands.none { " LOGIN" in it || " AUTHENTICATE" in it })
        assertTrue(pop3.commands.none { it.startsWith("USER") || it.startsWith("PASS") })

        val noStls = pop3Server(ScriptedPop3Server(MailSecurity.STARTTLS, stlsReply = "-ERR no"))
        assertEquals(CheckResult.Failed(ConnectionTrouble.NO_ENCRYPTION), incoming(noStls.config(MailSecurity.STARTTLS)))
        assertTrue(noStls.commands.none { it.startsWith("USER") || it.startsWith("PASS") })
    }

    @Test
    fun pop3Special() {
        val inUse = pop3Server(ScriptedPop3Server(passReply = "-ERR [IN-USE] busy"))
        assertEquals(CheckResult.Locked, incoming(inUse.config()))
        val delay = pop3Server(ScriptedPop3Server(passReply = "-ERR [LOGIN-DELAY] wait"))
        assertEquals(CheckResult.TryLater, incoming(delay.config()))
        val noUidl = pop3Server(ScriptedPop3Server(uidlLines = null))
        assertEquals(CheckResult.NoUidl, incoming(noUidl.config()))
        assertEquals(1, noUidl.commands.count { it.startsWith("PASS") })
    }

    @Test
    fun cancel() = runBlocking {
        val pop3 = pop3Server(ScriptedPop3Server(silentOnUidl = true))
        val call = launch(Dispatchers.Default) { check.incoming(pop3.config()) }
        withTimeout(5_000) { while ("UIDL" !in pop3.commands) delay(5) }
        withTimeout(1_000) { call.cancelAndJoin() }
        withTimeout(1_000) { while (pop3.clientsGone.get() < pop3.connections) delay(5) }

        val imap = imapServer(ScriptedImapServer(custom = { _, line -> " STATUS " in line }))
        val imapCall = launch(Dispatchers.Default) { check.incoming(imap.config()) }
        withTimeout(5_000) { while (imap.commands.none { " STATUS " in it }) delay(5) }
        withTimeout(1_000) { imapCall.cancelAndJoin() }
        withTimeout(1_000) { while (imap.clientsGone.get() < imap.connections) delay(5) }
    }

    @Test
    fun noUidlHasItsOwnMark() {
        val e = Pop3UnavailableException("x", noUidl = true)
        assertTrue(e.noUidl)
        assertFalse(Pop3UnavailableException("no UIDL").noUidl)
        assertNotNull(e)
    }

    @Test
    fun fetchKeepsItsMeaning() {
        assertEquals(ConnectionTrouble.UNREACHABLE, ConnectionTrouble.HOST_NOT_FOUND.forFetch())
        for (other in ConnectionTrouble.entries - ConnectionTrouble.HOST_NOT_FOUND) {
            assertEquals(other, other.forFetch())
        }
    }
}
