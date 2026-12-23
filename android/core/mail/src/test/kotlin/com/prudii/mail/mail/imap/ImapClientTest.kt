package com.prudii.mail.mail.imap

import app.cash.turbine.test
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.mail.net.ConnectionTrouble
import java.io.IOException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Base64
import javax.net.ssl.SSLSocketFactory
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real sockets, so real time; nearly every wait ends as soon as the event is there. */
class ImapClientTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val password = ImapAuth.Password("secret")
    private val rarely: () -> Long = { 60_000L }
    private val client = client()

    private fun client(
        timeouts: ImapTimeouts = ImapTimeouts(),
        tls: SSLSocketFactory = TestTls.clientSockets,
    ) = AngusImapClient(tls, timeouts) { System.nanoTime() / 1_000_000 }

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun greenMail(): GreenMail {
        val mail = GreenMail(ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAPS))
        mail.start()
        mail.setUser("user@example.org", "user", "secret")
        closeables += AutoCloseable { mail.stop() }
        return mail
    }

    private fun GreenMail.deliver() = userManager.getUser("user").deliver(
        GreenMailUtil.createTextEmail("user@example.org", "b@example.org", "s", "t", imaps.serverSetup),
    )

    private fun GreenMail.config(auth: ImapAuth = password) =
        ImapConfig("localhost", imaps.port, "user", auth)

    private fun scripted(server: ScriptedImapServer) = server.also { closeables += it }

    private fun ScriptedImapServer.config(auth: ImapAuth = password) =
        ImapConfig("localhost", port, "user", auth)

    private suspend fun awaitUntil(condition: () -> Boolean) =
        withTimeout(5_000) { while (!condition()) delay(5) }

    private fun lastEvent(server: ScriptedImapServer, client: ImapClient = this.client) =
        runBlocking { withTimeout(10_000) { client.idle(server.config(), rarely).toList().last() } }

    private fun loginCommands(server: ScriptedImapServer) =
        server.commands.count { " LOGIN" in it || " AUTHENTICATE" in it }

    @Test
    fun newMailEmitsChanged(): Unit = runBlocking {
        val mail = greenMail()
        client.idle(mail.config(), rarely).test(timeout = 5.seconds) {
            assertEquals(IdleEvent.Ready, awaitItem())
            mail.deliver()
            assertEquals(IdleEvent.Changed, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun inboxStateFollowsNewMail(): Unit = runBlocking {
        val mail = greenMail()
        val before = client.inboxState(mail.config())
        mail.deliver()
        mail.deliver()
        val after = client.inboxState(mail.config())

        assertEquals(before.uidValidity, after.uidValidity)
        assertEquals(before.uidNext + 2, after.uidNext)
        assertEquals(2, after.messages)
    }

    @Test
    fun mailBeforeIdleStartsIsReported(): Unit = runBlocking {
        val server = scripted(
            ScriptedImapServer(onIdle = { tag ->
                send("* 4 EXISTS")
                idleUntilDone(tag)
            }),
        )
        client.idle(server.config(), rarely).test(timeout = 5.seconds) {
            assertEquals(IdleEvent.Changed, awaitItem())
            assertEquals(IdleEvent.Ready, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun mailDuringRenewalIsReportedOnTheSameConnection(): Unit = runBlocking {
        var rounds = 0
        val server = scripted(
            ScriptedImapServer(onIdle = { tag ->
                send("+ idling")
                read()
                if (rounds++ == 0) send("* 4 EXISTS")
                send("$tag OK done")
            }),
        )
        val renew = MutableSharedFlow<Unit>()
        client.idle(server.config(), rarely, renew).test(timeout = 5.seconds) {
            assertEquals(IdleEvent.Ready, awaitItem())
            awaitUntil { renew.subscriptionCount.value == 1 }
            renew.emit(Unit)
            assertEquals(IdleEvent.Changed, awaitItem())
            assertEquals(IdleEvent.Ready, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(1, server.connections)
        assertEquals(1, server.commands.count { it == "DONE" })
    }

    @Test
    fun idleIsRenewedAfterRefreshMillis(): Unit = runBlocking {
        val server = scripted(ScriptedImapServer())
        client.idle(server.config(), { 50L }).test(timeout = 5.seconds) {
            repeat(5) { assertEquals(IdleEvent.Ready, awaitItem()) }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(1, server.connections)
    }

    @Test
    fun onlyMoreMessagesCountAsChange(): Unit = runBlocking {
        val server = scripted(
            ScriptedImapServer(onIdle = {
                send("+ idling")
                send("* 1 EXPUNGE")
                send("* 2 EXISTS")
                send("* OK Still here")
                send("* 1 FETCH (FLAGS (\\Seen))")
                send("* 3 EXISTS")
                send("* BYE")
            }),
        )
        val events = client.idle(server.config(), rarely).toList()
        assertEquals(
            listOf(IdleEvent.Ready, IdleEvent.Unchanged, IdleEvent.Changed),
            events.dropLast(1),
        )
    }

    @Test
    fun serverCloseEmitsLost() {
        val server = scripted(
            ScriptedImapServer(onIdle = {
                send("+ idling")
                Thread.sleep(50)
                close()
            }),
        )
        val lost = lastEvent(server) as IdleEvent.Lost
        assertTrue("${lost.afterMillis}", lost.afterMillis in 1..5_000)
    }

    @Test
    fun silentlyDeadConnectionIsNoticedAtRenewal(): Unit = runBlocking {
        val server = scripted(
            ScriptedImapServer(onIdle = {
                send("+ idling")
                while (true) read()
            }),
        )
        val events = withTimeout(8_000) {
            client(ImapTimeouts(readMillis = 2_000)).idle(server.config(), { 50L }).toList()
        }
        assertEquals(2, events.size)
        assertEquals(IdleEvent.Ready, events.first())
        assertTrue(events.last() is IdleEvent.Lost)
    }

    @Test
    fun serverEndingIdleByItselfIsLost() {
        val server = scripted(
            ScriptedImapServer(onIdle = { tag ->
                send("+ idling")
                send("$tag OK bye")
            }),
        )
        assertTrue(lastEvent(server) is IdleEvent.Lost)
    }

    @Test
    fun noIdleCapability() {
        val server = scripted(ScriptedImapServer(capabilities = "IMAP4rev1 AUTH=PLAIN"))
        assertEquals(IdleEvent.NotSupported, lastEvent(server))
        assertFalse(server.commands.any { "IDLE" in it })
    }

    @Test
    fun rejectedIdleCommandMeansNotSupported() {
        val unknown = scripted(ScriptedImapServer(onIdle = { send("$it BAD unknown") }))
        assertEquals(IdleEvent.NotSupported, lastEvent(unknown))
        val notNow = scripted(ScriptedImapServer(onIdle = { send("$it NO later") }))
        assertEquals(IdleEvent.Lost(0), lastEvent(notNow))
    }

    @Test
    fun aBadOnRenewalIsLostNotUnsupported() {
        val idles = java.util.concurrent.atomic.AtomicInteger()
        val server = scripted(
            ScriptedImapServer(onIdle = { tag ->
                if (idles.incrementAndGet() == 1) idleUntilDone(tag) else send("$tag BAD busy")
            }),
        )
        val last = runBlocking { withTimeout(10_000) { client.idle(server.config(), { 50L }).toList().last() } }
        assertTrue(last is IdleEvent.Lost)
    }

    @Test
    fun wrongPasswordTriesOnce() {
        for (abilities in listOf("IMAP4rev1 IDLE AUTH=PLAIN AUTH=LOGIN AUTH=XOAUTH2", "IMAP4rev1 IDLE")) {
            for (reply in listOf("NO [AUTHENTICATIONFAILED] Try again later", "NO wrong")) {
                val server = scripted(ScriptedImapServer(abilities, loginReply = reply))
                assertEquals(IdleEvent.NeedsLogin, lastEvent(server))
                assertEquals(1, loginCommands(server))
                assertEquals(1, server.connections)
            }
        }
    }

    @Test
    fun wrongPasswordAtGreenMail(): Unit = runBlocking {
        val config = greenMail().config(ImapAuth.Password("wrong"))
        assertEquals(listOf(IdleEvent.NeedsLogin), client.idle(config, rarely).toList())
        assertThrows(ImapLoginException::class.java) { runBlocking { client.inboxState(config) } }
    }

    @Test
    fun temporaryRefusalIsNoWrongPassword() {
        val replies = listOf(
            "NO [UNAVAILABLE] Temporary authentication failure",
            "NO [INUSE] locked",
            "NO [ALERT] Too many simultaneous connections. (Failure)",
            "NO [ALERT] Account exceeded command or bandwidth limits. (Failure)",
            "BAD what",
            "OK\r\n* BYE overloaded",
        )
        for (reply in replies) {
            val server = scripted(ScriptedImapServer(loginReply = reply))
            assertEquals(reply, IdleEvent.Lost(0), lastEvent(server))
            assertEquals(1, loginCommands(server))
        }
    }

    @Test
    fun oauthTokenIsFetchedPerConnect(): Unit = runBlocking {
        var asked = 0
        val server = scripted(ScriptedImapServer("IMAP4rev1 IDLE AUTH=PLAIN AUTH=XOAUTH2 SASL-IR"))
        val config = server.config(ImapAuth.OAuth("a") { "token-${++asked}" })
        repeat(2) { assertEquals(IdleEvent.Ready, client.idle(config, rarely).first()) }

        assertEquals(2, asked)
        val sent = server.commands.filter { "AUTHENTICATE XOAUTH2" in it }
            .map { String(Base64.getDecoder().decode(it.substringAfterLast(' '))) }
        assertEquals(List(2) { "user=user\u0001auth=Bearer token-${it + 1}\u0001\u0001" }, sent)
    }

    @Test
    fun tokenIsNeverSentAsPassword(): Unit = runBlocking {
        val server = scripted(ScriptedImapServer("IMAP4rev1 IDLE AUTH=PLAIN"))
        val config = server.config(ImapAuth.OAuth("a") { "token" })
        assertEquals(listOf(IdleEvent.Lost(0)), client.idle(config, rarely).toList())
        assertEquals(0, loginCommands(server))
    }

    @Test
    fun failingTokenIsLostUnlessTheUserMustSignIn(): Unit = runBlocking {
        fun config(token: suspend () -> String) = ImapConfig("localhost", 1, "user", ImapAuth.OAuth("a", token = token))
        val offline = config { throw IOException("offline") }
        assertEquals(listOf(IdleEvent.Lost(0, ConnectionTrouble.UNREACHABLE)), client.idle(offline, rarely).toList())
        val signedOut = config { throw ImapLoginException() }
        assertEquals(listOf(IdleEvent.NeedsLogin), client.idle(signedOut, rarely).toList())
        val hanging = config { awaitCancellation() }
        val impatient = client(ImapTimeouts(readMillis = 50))
        assertEquals(listOf(IdleEvent.Lost(0)), impatient.idle(hanging, rarely).toList())
    }

    private fun oauthConfig(
        server: ScriptedImapServer,
        onRefused: suspend () -> Unit = {},
        token: suspend () -> String,
    ) = server.config(ImapAuth.OAuth("a", onRefused, token))

    private fun renewing(accepted: Set<String>) = scripted(
        ScriptedImapServer("IMAP4rev1 IDLE AUTH=PLAIN AUTH=XOAUTH2 SASL-IR", acceptedTokens = accepted),
    )

    @Test
    fun aRefusedTokenIsRenewedOnce(): Unit = runBlocking {
        var refused = 0
        var fresh = false
        val server = renewing(setOf("new"))
        val config = oauthConfig(server, { refused++; fresh = true }) { if (fresh) "new" else "old" }
        assertEquals(3, client.inboxState(config).messages)
        assertEquals(1, refused)
        assertEquals(2, loginCommands(server))

        refused = 0
        fresh = false
        val idleServer = renewing(setOf("new"))
        val idleConfig = oauthConfig(idleServer, { refused++; fresh = true }) { if (fresh) "new" else "old" }
        assertEquals(IdleEvent.Ready, client.idle(idleConfig, rarely).first())
        assertEquals(1, refused)
        assertEquals(2, loginCommands(idleServer))
    }

    @Test
    fun twoRefusalsNeedTheLogin(): Unit = runBlocking {
        var refused = 0
        val server = renewing(emptySet())
        val config = oauthConfig(server, { refused++ }) { "old" }
        assertThrows(ImapLoginException::class.java) { runBlocking { client.inboxState(config) } }
        assertEquals(2, loginCommands(server))
        assertEquals(1, refused)

        val idleServer = renewing(emptySet())
        var idleRefused = 0
        val idleConfig = oauthConfig(idleServer, { idleRefused++ }) { "old" }
        assertEquals(listOf(IdleEvent.NeedsLogin), client.idle(idleConfig, rarely).toList())
        assertEquals(2, loginCommands(idleServer))
        assertEquals(1, idleRefused)
    }

    @Test
    fun aTokenThatNeedsTheUserIsNotAskedTwice(): Unit = runBlocking {
        var refused = 0
        var asked = 0
        val config = ImapConfig(
            "localhost", 1, "user",
            ImapAuth.OAuth("a", { refused++ }) { asked++; throw ImapLoginException() },
        )
        assertThrows(ImapLoginException::class.java) { runBlocking { client.inboxState(config) } }
        assertEquals(1, asked)
        assertEquals(listOf(IdleEvent.NeedsLogin), client.idle(config, rarely).toList())
        assertEquals(2, asked)
        assertEquals(0, refused)
    }

    @Test
    fun aFailingRenewalEndsAsTheFailureNotAsACrash(): Unit = runBlocking {
        val server = renewing(emptySet())
        fun config(failure: Exception) = oauthConfig(server, { throw failure }) { "old" }

        val io = config(IOException("x"))
        val e = assertThrows(ImapUnavailableException::class.java) { runBlocking { client.inboxState(io) } }
        assertEquals(ConnectionTrouble.UNREACHABLE, e.trouble)
        assertEquals(listOf(IdleEvent.Lost(0, ConnectionTrouble.UNREACHABLE)), client.idle(io, rarely).toList())

        val other = config(IllegalStateException("x"))
        val o = assertThrows(ImapUnavailableException::class.java) { runBlocking { client.inboxState(other) } }
        assertEquals(ConnectionTrouble.SERVER, o.trouble)
        assertEquals(listOf(IdleEvent.Lost(0, ConnectionTrouble.SERVER)), client.idle(other, rarely).toList())

        val signedOut = config(ImapLoginException())
        assertThrows(ImapLoginException::class.java) { runBlocking { client.inboxState(signedOut) } }
        assertEquals(listOf(IdleEvent.NeedsLogin), client.idle(signedOut, rarely).toList())
    }

    @Test
    fun cancellationInTheRenewalPropagates() {
        val server = renewing(emptySet())
        val config = oauthConfig(server, { throw kotlinx.coroutines.CancellationException("c") }) { "old" }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking { client.inboxState(config) }
        }
    }

    @Test
    fun aRefusedPasswordIsNotTriedAgain() {
        val server = scripted(ScriptedImapServer(loginReply = "NO wrong"))
        assertThrows(ImapLoginException::class.java) { runBlocking { client.inboxState(server.config()) } }
        assertEquals(1, loginCommands(server))
    }

    @Test
    fun aLostConnectionTellsTheTrouble() {
        val port = ServerSocket(0).use { it.localPort }
        val config = ImapConfig("localhost", port, "user", password)
        assertEquals(
            listOf(IdleEvent.Lost(0, ConnectionTrouble.UNREACHABLE)),
            runBlocking { client.idle(config, rarely).toList() },
        )
    }

    @Test
    fun certificateIsChecked() {
        val mail = greenMail()
        fun failure(client: ImapClient, config: ImapConfig) =
            assertThrows(ImapUnavailableException::class.java) {
                runBlocking { client.inboxState(config) }
            }.also { assertEquals(ConnectionTrouble.INSECURE, it.trouble) }.message

        val systemTrust = client(tls = SSLSocketFactory.getDefault() as SSLSocketFactory)
        assertEquals("SSLHandshakeException", failure(systemTrust, mail.config()))
        // The certificate is trusted, but belongs to another host name.
        val wrongHost = mail.config().copy(host = "127.0.0.1")
        assertEquals("SSLHandshakeException", failure(client, wrongHost))
    }

    @Test
    fun cancellationClosesTheIdleConnection(): Unit = runBlocking {
        val server = scripted(ScriptedImapServer())
        val ready = MutableSharedFlow<IdleEvent>(replay = 1)
        val job = launch(Dispatchers.Default) {
            client.idle(server.config(), rarely).collect { ready.emit(it) }
        }
        assertEquals(IdleEvent.Ready, ready.first())
        withTimeout(2_000) { job.cancelAndJoin() }
        awaitUntil { server.clientsGone.get() == 1 }
    }

    @Test
    fun cancellationUnblocksASilentServer(): Unit = runBlocking {
        val silent = scripted(ScriptedImapServer(greeting = null))
        val job = launch(Dispatchers.Default) { client.inboxState(silent.config()) }
        awaitUntil { silent.connections == 1 }
        delay(200) // time for the handshake
        withTimeout(2_000) { job.cancelAndJoin() }
        awaitUntil { silent.clientsGone.get() == 1 }
    }

    @Test
    fun cancellationUnblocksTheHandshake(): Unit = runBlocking {
        ServerSocket(0).use { mute ->
            val accepted = async(Dispatchers.IO) { mute.accept() }
            val job = launch(Dispatchers.Default) {
                client.inboxState(ImapConfig("localhost", mute.localPort, "user", password))
            }
            accepted.await().use { socket ->
                withTimeout(2_000) { job.cancelAndJoin() }
                socket.soTimeout = 2_000
                val closedByClient = try {
                    socket.getInputStream().readAllBytes()
                    true
                } catch (_: SocketTimeoutException) {
                    false
                } catch (_: IOException) {
                    true
                }
                assertTrue(closedByClient)
            }
        }
    }

    @Test
    fun secretsAreRedacted() {
        for (auth in listOf(password, ImapAuth.OAuth("a") { "secret" })) {
            val text = "$auth ${ImapConfig("mail.example.org", 993, "user@example.org", auth)}"
            assertFalse(text, "secret" in text || "example.org" in text)
        }
    }
}
