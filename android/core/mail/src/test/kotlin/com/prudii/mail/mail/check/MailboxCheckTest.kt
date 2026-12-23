package com.prudii.mail.mail.check

import com.prudii.mail.mail.graph.GraphBusyException
import com.prudii.mail.mail.graph.GraphFolder
import com.prudii.mail.mail.graph.GraphGoneException
import com.prudii.mail.mail.graph.GraphMailClient
import com.prudii.mail.mail.graph.GraphRefusedException
import com.prudii.mail.mail.graph.MailPage
import com.prudii.mail.mail.graph.MailPlace
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapTimeouts
import com.prudii.mail.mail.imap.ScriptedImapServer
import com.prudii.mail.mail.imap.TestTls
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.SocketPop3Client
import com.prudii.mail.mail.smtp.SocketSmtpClient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs in Robolectric's loader like the other tests with scripted servers: they share one [TestTls]. */
@RunWith(RobolectricTestRunner::class)
class MailboxCheckTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val accountCheck = AccountCheck(
        AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 },
        SocketPop3Client(TestTls.clientSockets),
        SocketSmtpClient(TestTls.clientSockets),
    )

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private class FakeGraph(val answer: () -> Map<String, String>) : GraphMailClient {
        val asked = mutableListOf<List<String>>()

        override suspend fun wellKnown(token: String, names: List<String>): Map<String, String> {
            asked += names
            return answer()
        }

        override suspend fun folders(token: String): List<GraphFolder> = throw UnsupportedOperationException()
        override suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage = throw UnsupportedOperationException()
        override suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage = throw UnsupportedOperationException()
        override suspend fun places(token: String, ids: List<String>): Map<String, MailPlace?> = throw UnsupportedOperationException()
        override suspend fun setRead(token: String, id: String, read: Boolean) = throw UnsupportedOperationException()
        override suspend fun setStarred(token: String, id: String, starred: Boolean) = throw UnsupportedOperationException()
        override suspend fun move(token: String, id: String, folderId: String): String = throw UnsupportedOperationException()
        override suspend fun delete(token: String, id: String) = throw UnsupportedOperationException()
    }

    private fun outlook(answer: () -> Map<String, String>): Pair<MailboxResult, FakeGraph> {
        val graph = FakeGraph(answer)
        val result = runBlocking { withTimeout(20_000) { MailboxCheck(graph, accountCheck).outlook("tok") } }
        return result to graph
    }

    @Test
    fun noMailbox() {
        val (ok, graph) = outlook { mapOf("inbox" to "id1") }
        assertEquals(MailboxResult.Ok, ok)
        assertEquals(listOf(listOf("inbox")), graph.asked)
        assertEquals(MailboxResult.NoMailbox, outlook { emptyMap() }.first)
        assertEquals(MailboxResult.NoMailbox, outlook { throw GraphRefusedException() }.first)
        assertEquals(MailboxResult.NoMailbox, outlook { throw GraphGoneException() }.first)
        assertEquals(MailboxResult.Failed(CheckResult.Failed(ConnectionTrouble.SERVER)), outlook { throw GraphBusyException(null) }.first)
    }

    private fun gmail(server: ScriptedImapServer, token: String = "fresh"): MailboxResult {
        closeables += server
        val check = MailboxCheck(FakeGraph { emptyMap() }, accountCheck, "localhost", server.port)
        return runBlocking { withTimeout(20_000) { check.gmail("me@example.test", token) } }
    }

    @Test
    fun gmailOk() {
        val server = ScriptedImapServer("IMAP4rev1 IDLE AUTH=PLAIN AUTH=XOAUTH2 SASL-IR", acceptedTokens = setOf("fresh"))
        assertEquals(MailboxResult.Ok, gmail(server))
    }

    @Test
    fun gmailRefused() {
        val server = ScriptedImapServer("IMAP4rev1 IDLE AUTH=PLAIN AUTH=XOAUTH2 SASL-IR", acceptedTokens = setOf("other"))
        val result = gmail(server)
        assertTrue(result.toString(), result is MailboxResult.Failed && result.result is CheckResult.LoginRefused)
    }
}
