package com.prudii.mail.mail.pop3

import com.prudii.mail.data.MailSecurity

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
import java.io.ByteArrayOutputStream
import java.io.OutputStream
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
        security: MailSecurity = MailSecurity.TLS,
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
        val config = Pop3Config("localhost", mail.pop3s.port, MailSecurity.TLS, "user", "secret")

        assertEquals(Pop3Listing.Uidls(emptyList(), null), list(config))

        repeat(2) {
            mail.userManager.getUser("user").deliver(
                GreenMailUtil.createTextEmail("user@example.org", "b@example.org", "s", "t", mail.pop3s.serverSetup),
            )
        }
        val listing = list(config) as Pop3Listing.Uidls
        assertEquals(2, listing.values.toSet().size)
        assertEquals(listing, list(config))
        assertEquals(Pop3Listing.NeedsLogin(), list(config.copy(password = "wrong")))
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
            "-ERR [AUTH] no" to Pop3Listing.NeedsLogin(),
            "-ERR no" to Pop3Listing.NeedsLogin(),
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
        Pop3Listing.NeedsLogin(),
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
        assertEquals(Pop3Listing.NeedsLogin(), list(config.copy(user = "a\r\nDELE 1")))
        assertEquals(Pop3Listing.NeedsLogin(), list(config.copy(password = "a\nDELE 1")))
        assertEquals(0, server.connections)
    }

    @Test
    fun starttlsUpgradesBeforeTheLogin() {
        val server = scripted(ScriptedPop3Server(MailSecurity.STARTTLS))
        assertEquals(
            Pop3Listing.Uidls(listOf("a", "b"), null),
            list(server.config(MailSecurity.STARTTLS)),
        )
        server.awaitClientGone()
        assertEquals(listOf("STLS") + session, server.commands.toList())
    }

    @Test
    fun starttlsIsRequired() {
        val server = scripted(ScriptedPop3Server(MailSecurity.STARTTLS, stlsReply = "-ERR no"))
        assertEquals("no STLS", failure(server.config(MailSecurity.STARTTLS)))
        server.awaitClientGone()
        assertEquals(listOf("STLS", "QUIT"), server.commands.toList())
    }

    @Test
    fun dataInjectedBeforeTheHandshakeIsDropped() {
        val server = scripted(
            ScriptedPop3Server(MailSecurity.STARTTLS, injected = "-ERR [IN-USE] injected"),
        )
        assertTrue(list(server.config(MailSecurity.STARTTLS)) is Pop3Listing.Uidls)
    }

    @Test
    fun failuresTellWhatIsWrong() {
        val noStls = scripted(ScriptedPop3Server(MailSecurity.STARTTLS, stlsReply = "-ERR no"))
        assertEquals(ConnectionTrouble.NO_ENCRYPTION, trouble(noStls.config(MailSecurity.STARTTLS)))
        val server = scripted(ScriptedPop3Server(MailSecurity.TLS))
        val systemTrust = SocketPop3Client(SSLSocketFactory.getDefault() as SSLSocketFactory)
        assertEquals(ConnectionTrouble.INSECURE, trouble(server.config(), systemTrust))
        val closedPort = ServerSocket(0).use { it.localPort }
        assertEquals(ConnectionTrouble.UNREACHABLE, trouble(server.config().copy(port = closedPort)))
    }

    @Test
    fun certificateAndHostNameAreChecked() {
        val systemTrust = SocketPop3Client(SSLSocketFactory.getDefault() as SSLSocketFactory)
        for (security in MailSecurity.entries) {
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

    private fun <T> inSession(server: ScriptedPop3Server, work: suspend (Pop3Session) -> T) =
        runBlocking { withTimeout(60_000) { client.session(server.config(), work) } }

    private fun <T> done(outcome: Pop3Outcome<T>): T = (outcome as Pop3Outcome.Done<T>).value

    private fun retrieved(mail: ByteArray): ByteArray {
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to mail)))
        val out = ByteArrayOutputStream()
        assertTrue(done(inSession(server) { it.retrieve(1, out, 1L shl 30) }))
        return out.toByteArray()
    }

    @Test
    fun retrieveKeepsBytes() {
        val mail = ".leading dot\r\n..two\r\n.\r\n".toByteArray() +
            ByteArray(128) { (it + 128).toByte() } + "\r\n".toByteArray() +
            ByteArray(100_000) { 'a'.code.toByte() } + "\r\n\r\nlast\r\n".toByteArray()
        assertTrue(mail.contentEquals(retrieved(mail)))
    }

    @Test
    fun retrieveStreams() {
        val line = ByteArray(78) { 'x'.code.toByte() } + "\r\n".toByteArray()
        val mail = ByteArray(30 * 1024 * 1024) { line[it % line.size] }
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to mail)))
        var written = 0L
        var sentAtFirstMiB = -1L
        val out = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
                if (written >= 1024 * 1024 && sentAtFirstMiB < 0) sentAtFirstMiB = server.sentBytes.get()
            }
        }
        assertTrue(done(inSession(server) { it.retrieve(1, out, 100L * 1024 * 1024) }))
        assertEquals(mail.size.toLong(), written)
        // The server was far from done when the first MiB arrived.
        assertTrue("sent $sentAtFirstMiB", sentAtFirstMiB in 0 until 20L * 1024 * 1024)
    }

    @Test
    fun cutDuringRetrieve() {
        val mail = ByteArray(5_000) { 'a'.code.toByte() } + "\r\n".toByteArray()
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to mail), cutRetrieveAfter = 1_000))
        assertThrows(Pop3UnavailableException::class.java) {
            inSession(server) { it.retrieve(1, ByteArrayOutputStream(), 1L shl 20) }
        }
        server.awaitClientGone()
        assertFalse("QUIT" in server.commands)
    }

    @Test
    fun failedCallBreaksTheSession() {
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to "a\r\n".toByteArray())))
        // The refused RETR leaves the connection healthy, but the session must not end normally.
        assertThrows(Pop3UnavailableException::class.java) {
            inSession(server) {
                try {
                    it.retrieve(7, ByteArrayOutputStream(), 1_000)
                } catch (_: Pop3UnavailableException) {
                }
            }
        }
        server.awaitClientGone()
        assertFalse("QUIT" in server.commands)
    }

    @Test
    fun tooLarge() {
        val mail = ByteArray(1_000) { 'a'.code.toByte() } + "\r\n".toByteArray()
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to mail)))
        assertFalse(done(inSession(server) { it.retrieve(1, ByteArrayOutputStream(), 100) }))
        server.awaitClientGone()
        assertFalse("QUIT" in server.commands)
    }

    @Test
    fun workThrows() {
        val server = scripted(ScriptedPop3Server())
        assertThrows(IllegalStateException::class.java) {
            inSession(server) {
                it.delete(1)
                error("stop")
            }
        }
        server.awaitClientGone()
        assertTrue("DELE 1" in server.commands)
        assertFalse("QUIT" in server.commands)
    }

    @Test
    fun quitFails() {
        val server = scripted(ScriptedPop3Server(answersQuit = false))
        assertThrows(Pop3UnavailableException::class.java) { inSession(server) { it.delete(1) } }
        server.awaitClientGone()
        assertEquals("QUIT", server.commands.last())
    }

    @Test
    fun noTop() {
        val server = scripted(ScriptedPop3Server(knowsTop = false, mails = mapOf(1 to "a\r\n".toByteArray())))
        val out = ByteArrayOutputStream()
        val retrieved = done(
            inSession(server) {
                assertEquals(null, it.headers(1))
                it.retrieve(1, out, 1_000)
            },
        )
        assertTrue(retrieved)
        server.awaitClientGone()
        assertEquals("QUIT", server.commands.last())
    }

    @Test
    fun duplicateUidl() {
        val server = scripted(ScriptedPop3Server(uidlLines = listOf("1 same", "2 same")))
        val items = done(inSession(server) { it.items })
        assertEquals(listOf(Pop3Item(1, "same"), Pop3Item(2, "same")), items)
    }

    @Test
    fun headersAndSizes() {
        val mail = "Subject: x\r\n\r\n.body\r\n".toByteArray()
        val server = scripted(ScriptedPop3Server(mails = mapOf(1 to mail)))
        val (headers, sizes) = done(inSession(server) { it.headers(1) to it.sizes() })
        assertEquals("Subject: x\r\n", String(headers!!))
        assertEquals(mapOf(1 to mail.size.toLong()), sizes)
    }

    @Test
    fun stoppedSessionsNeverRunTheWork() {
        val server = scripted(ScriptedPop3Server(passReply = "-ERR [IN-USE] locked"))
        val outcome = inSession(server) { error("not reached") }
        assertEquals(Pop3Outcome.Stopped(Pop3Listing.InUse), outcome)
    }

    @Test
    fun secretsStayOutOfToString() {
        val text = Pop3Config("h.example", 995, MailSecurity.TLS, "someone", "hunter2").toString()
        assertEquals("Pop3Config(redacted)", text)
    }
}
