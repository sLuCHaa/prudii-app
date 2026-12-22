package com.prudii.mail.mail.pop3

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Pop3ClientTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val client = SocketPop3Client(TestTls.clientSockets)
    private val session = listOf("USER user", "PASS secret", "CAPA", "UIDL", "QUIT")

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun scripted(server: ScriptedPop3Server) = server.also { closeables += it }

    private fun ScriptedPop3Server.config(
        security: Pop3Security = Pop3Security.TLS,
        host: String = "localhost",
    ) = Pop3Config(host, port, security, "user", "secret")

    private fun list(config: Pop3Config, with: Pop3Client = client) =
        runBlocking { withTimeout(20_000) { with.list(config) } }

    private fun failure(config: Pop3Config, with: Pop3Client = client) =
        assertThrows(Pop3UnavailableException::class.java) { list(config, with) }.message

    private fun trouble(config: Pop3Config, with: Pop3Client = client) =
        assertThrows(Pop3UnavailableException::class.java) { list(config, with) }.trouble

    private fun ScriptedPop3Server.awaitClientGone() = runBlocking {
        withTimeout(5_000) { while (clientsGone.get() < connections) delay(5) }
    }

    @Test
    fun listsARealMailbox() {
        val mail = GreenMail(ServerSetup(0, "localhost", ServerSetup.PROTOCOL_POP3S))
        mail.start()
        closeables += AutoCloseable { mail.stop() }
        mail.setUser("user@example.org", "user", "secret")
        val config = Pop3Config("localhost", mail.pop3s.port, Pop3Security.TLS, "user", "secret")

        assertEquals(Pop3Listing.Uidls(emptyList(), null), list(config))

        repeat(2) {
            mail.userManager.getUser("user").deliver(
                GreenMailUtil.createTextEmail("user@example.org", "b@example.org", "s", "t", mail.pop3s.serverSetup),
            )
        }
        val listing = list(config) as Pop3Listing.Uidls
        assertEquals(2, listing.values.toSet().size)
        assertEquals(listing, list(config))
        assertEquals(Pop3Listing.NeedsLogin, list(config.copy(password = "wrong")))
    }

    @Test
    fun neverDeletes() {
        val server = scripted(ScriptedPop3Server())
        assertEquals(Pop3Listing.Uidls(listOf("a", "b"), null), list(server.config()))
        server.awaitClientGone()
        assertEquals(session, server.commands.toList())
    }

    @Test
    fun loginDelayIsReadFromCapa() {
        val server = scripted(ScriptedPop3Server(capabilities = listOf("UIDL", "LOGIN-DELAY 900 USER")))
        assertEquals(900, (list(server.config()) as Pop3Listing.Uidls).loginDelaySeconds)
    }

    @Test
    fun capaIsOptionalAndTheListingIsUnstuffed() {
        val server = scripted(ScriptedPop3Server(capabilities = null, uidlLines = listOf("1 ..x", "2 .y")))
        assertEquals(Pop3Listing.Uidls(listOf("..x", ".y"), null), list(server.config()))
    }

    @Test
    fun refusedLogins() {
        val expected = mapOf(
            "-ERR [IN-USE] locked" to Pop3Listing.InUse,
            "-ERR [LOGIN-DELAY] wait" to Pop3Listing.TooSoon,
            "-ERR [AUTH] no" to Pop3Listing.NeedsLogin,
            "-ERR no" to Pop3Listing.NeedsLogin,
        )
        for ((reply, listing) in expected) {
            for (server in listOf(ScriptedPop3Server(passReply = reply), ScriptedPop3Server(userReply = reply))) {
                scripted(server)
                assertEquals(reply, listing, list(server.config()))
                server.awaitClientGone()
                assertEquals("QUIT", server.commands.last())
                assertEquals(1, server.commands.count { it.startsWith("USER") })
                assertTrue(server.commands.count { it.startsWith("PASS") } <= 1)
                assertFalse("UIDL" in server.commands)
            }
        }
    }

    private fun assertRefused(expected: Pop3Listing, vararg texts: String) {
        for (text in texts) {
            val server = scripted(ScriptedPop3Server(passReply = "-ERR $text"))
            assertEquals(text, expected, list(server.config()))
        }
    }

    @Test
    fun lockedMailboxWithoutACodeIsInUse() = assertRefused(
        Pop3Listing.InUse,
        "Unable to lock maildrop",
        "maildrop already locked",
        "Mailbox is locked by another session, try again later",
        "Your mailbox is in use",
        "Can't get lock. Mailbox busy",
        "[X-OTHER] mailbox locked",
    )

    @Test
    fun tooManyLoginsWithoutACodeAreTooSoon() = assertRefused(
        Pop3Listing.TooSoon,
        "Too many logins, try again later",
        "too many login attempts",
        "Logins too frequent",
        "Too frequent login",
        "login is too frequent",
    )

    @Test
    fun temporaryTroubleWithoutACodeIsNotALoginFailure() {
        for (text in listOf("Temporary problem", "Service temporarily unavailable", "Please try again later")) {
            val server = scripted(ScriptedPop3Server(passReply = "-ERR $text"))
            // The message goes to the log, so it must not contain the reply.
            assertEquals(text, "login unavailable", failure(server.config()))
        }
    }

    @Test
    fun plainServerFailuresAreNotALoginFailure() {
        for (text in listOf(
            "Temporary authentication failure",
            "Internal server error",
            "Authentication service unavailable",
        )) {
            val server = scripted(ScriptedPop3Server(passReply = "-ERR $text"))
            assertEquals(text, "login unavailable", failure(server.config()))
        }
    }

    @Test
    fun wrongLoginWinsOverEverythingElseInTheText() = assertRefused(
        Pop3Listing.NeedsLogin,
        "Account locked",
        "Your account has been temporarily disabled, try again later",
        "[AUTH] mailbox locked, try again later",
        "Wrong password, try again",
        "Invalid user name or password. Please try again later",
        "Password incorrect, mailbox locked",
        "Authentication failed: too many logins",
        "authentication failure, try again",
        "Username and password not accepted, try again",
        "Something else",
    )

    @Test
    fun serverTroubleIsNotALoginFailure() {
        val temporary = scripted(ScriptedPop3Server(passReply = "-ERR [SYS/TEMP] later"))
        assertEquals("login unavailable", failure(temporary.config()))
        temporary.awaitClientGone()
        assertEquals("QUIT", temporary.commands.last())

        val gone = scripted(ScriptedPop3Server(passReply = null))
        assertEquals("connection closed", failure(gone.config()))
    }

    @Test
    fun serverWithoutUidlFails() {
        val server = scripted(ScriptedPop3Server(uidlLines = null))
        assertEquals("no UIDL", failure(server.config()))
        server.awaitClientGone()
        assertEquals("QUIT", server.commands.last())
    }

    @Test
    fun brokenListingsFail() {
        assertEquals("bad reply", failure(scripted(ScriptedPop3Server(uidlLines = listOf("1"))).config()))
        val long = ScriptedPop3Server(uidlLines = listOf("1 " + "x".repeat(5_000)))
        assertEquals("line too long", failure(scripted(long).config()))
        val many = ScriptedPop3Server(uidlLines = List(100_001) { "$it u$it" })
        assertEquals("too many lines", failure(scripted(many).config()))
        // Every line and their number are allowed, but not 18 MB in total.
        val large = ScriptedPop3Server(uidlLines = List(9_000) { "$it " + "x".repeat(2_000) })
        assertEquals("too many lines", failure(scripted(large).config()))
    }

    @Test
    fun lineBreaksInCredentialsAreNeverSent() {
        val server = scripted(ScriptedPop3Server())
        val config = server.config()
        assertEquals(Pop3Listing.NeedsLogin, list(config.copy(user = "a\r\nDELE 1")))
        assertEquals(Pop3Listing.NeedsLogin, list(config.copy(password = "a\nDELE 1")))
        assertEquals(0, server.connections)
    }

    @Test
    fun starttlsUpgradesBeforeTheLogin() {
        val server = scripted(ScriptedPop3Server(Pop3Security.STARTTLS))
        assertEquals(
            Pop3Listing.Uidls(listOf("a", "b"), null),
            list(server.config(Pop3Security.STARTTLS)),
        )
        server.awaitClientGone()
        assertEquals(listOf("STLS") + session, server.commands.toList())
    }

    @Test
    fun starttlsIsRequired() {
        val server = scripted(ScriptedPop3Server(Pop3Security.STARTTLS, stlsReply = "-ERR no"))
        assertEquals("no STLS", failure(server.config(Pop3Security.STARTTLS)))
        server.awaitClientGone()
        assertEquals(listOf("STLS", "QUIT"), server.commands.toList())
    }

    @Test
    fun dataInjectedBeforeTheHandshakeIsDropped() {
        val server = scripted(
            ScriptedPop3Server(Pop3Security.STARTTLS, injected = "-ERR [IN-USE] injected"),
        )
        assertTrue(list(server.config(Pop3Security.STARTTLS)) is Pop3Listing.Uidls)
    }

    @Test
    fun failuresTellWhatIsWrong() {
        val noStls = scripted(ScriptedPop3Server(Pop3Security.STARTTLS, stlsReply = "-ERR no"))
        assertEquals(ConnectionTrouble.NO_ENCRYPTION, trouble(noStls.config(Pop3Security.STARTTLS)))
        val server = scripted(ScriptedPop3Server(Pop3Security.TLS))
        val systemTrust = SocketPop3Client(SSLSocketFactory.getDefault() as SSLSocketFactory)
        assertEquals(ConnectionTrouble.INSECURE, trouble(server.config(), systemTrust))
        val closedPort = ServerSocket(0).use { it.localPort }
        assertEquals(ConnectionTrouble.UNREACHABLE, trouble(server.config().copy(port = closedPort)))
    }

    @Test
    fun certificateAndHostNameAreChecked() {
        val systemTrust = SocketPop3Client(SSLSocketFactory.getDefault() as SSLSocketFactory)
        for (security in Pop3Security.entries) {
            val server = scripted(ScriptedPop3Server(security))
            assertEquals("SSLHandshakeException", failure(server.config(security), systemTrust))
            assertEquals("SSLHandshakeException", failure(server.config(security, host = "127.0.0.1")))
            assertFalse(server.commands.any { it.startsWith("USER") || it.startsWith("PASS") })
        }
    }

    @Test
    fun silentServerTimesOut() {
        val server = scripted(ScriptedPop3Server(silentOnUidl = true))
        val impatient = SocketPop3Client(TestTls.clientSockets, readMillis = 200)
        assertEquals("SocketTimeoutException", failure(server.config(), impatient))
    }

    @Test
    fun cancellingClosesTheSocketAtOnce(): Unit = runBlocking {
        val server = scripted(ScriptedPop3Server(silentOnUidl = true))
        val call = launch(Dispatchers.Default) { client.list(server.config()) }
        withTimeout(5_000) { while ("UIDL" !in server.commands) delay(5) }
        // Far below the read timeout of 30 s.
        withTimeout(2_000) { call.cancelAndJoin() }
        server.awaitClientGone()
    }

    @Test
    fun secretsStayOutOfToString() {
        val text = Pop3Config("h.example", 995, Pop3Security.TLS, "someone", "hunter2").toString()
        assertEquals("Pop3Config(redacted)", text)
    }
}
