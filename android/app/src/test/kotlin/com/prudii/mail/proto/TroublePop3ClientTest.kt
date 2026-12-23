package com.prudii.mail.proto

import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.TroubleSink
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Outcome
import com.prudii.mail.mail.pop3.Pop3Security
import com.prudii.mail.mail.pop3.Pop3Session
import com.prudii.mail.mail.pop3.Pop3UnavailableException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TroublePop3ClientTest {
    private val config = Pop3Config("host", 995, Pop3Security.TLS, "user", "pw")

    private class Failing : Pop3Client {
        override suspend fun list(config: Pop3Config): Pop3Listing =
            throw Pop3UnavailableException("x", ConnectionTrouble.NO_ENCRYPTION)

        override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> =
            throw Pop3UnavailableException("x", ConnectionTrouble.NO_ENCRYPTION)
    }

    @Test
    fun sessionRemembersTheTrouble() {
        val sink = TroubleSink()
        val client = TroublePop3Client(Failing(), sink)
        assertThrows(Pop3UnavailableException::class.java) { runBlocking { client.session(config) { } } }
        assertEquals(ConnectionTrouble.NO_ENCRYPTION, sink.last)
    }
}
