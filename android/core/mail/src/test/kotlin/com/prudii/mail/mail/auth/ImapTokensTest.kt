package com.prudii.mail.mail.auth

import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ImapTokensTest {
    private class Fake(var result: TokenResult) : TokenProvider {
        val refusals = mutableListOf<Pair<String, TokenUse>>()

        override suspend fun token(accountId: String, use: TokenUse) = result

        override suspend fun refused(accountId: String, use: TokenUse) {
            refusals += accountId to use
        }
    }

    @Test
    fun anOkTokenIsPassedOn(): Unit = runBlocking {
        val auth = Fake(TokenResult.Ok("t")).imapAuth("a", TokenUse.GMAIL_IMAP)
        assertEquals("a", auth.accountId)
        assertEquals("t", auth.token())
    }

    @Test
    fun needsLoginIsALoginException() {
        val auth = Fake(TokenResult.NeedsLogin).imapAuth("a", TokenUse.GMAIL_IMAP)
        assertThrows(ImapLoginException::class.java) { runBlocking<Unit> { auth.token() } }
    }

    @Test
    fun offlineIsUnreachable() {
        val auth = Fake(TokenResult.Offline).imapAuth("a", TokenUse.GMAIL_IMAP)
        val e = assertThrows(ImapUnavailableException::class.java) { runBlocking<Unit> { auth.token() } }
        assertEquals(ConnectionTrouble.UNREACHABLE, e.trouble)
    }

    @Test
    fun onRefusedTellsTheProviderAccountAndUse(): Unit = runBlocking {
        val provider = Fake(TokenResult.Ok("t"))
        provider.imapAuth("acc", TokenUse.OUTLOOK_IMAP).onRefused()
        assertEquals(listOf("acc" to TokenUse.OUTLOOK_IMAP), provider.refusals)
    }

    @Test
    fun theTokenIsRedacted() {
        val text = "${TokenResult.Ok("secret")} ${Fake(TokenResult.Ok("secret")).imapAuth("a", TokenUse.GRAPH)}"
        assertFalse(text, "secret" in text)
    }
}
