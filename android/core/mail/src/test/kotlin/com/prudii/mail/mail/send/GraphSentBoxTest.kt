package com.prudii.mail.mail.send

import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.graph.FakeGraphMailbox
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class BoxTokens : TokenProvider {
    override suspend fun token(accountId: String, use: TokenUse): TokenResult = TokenResult.Ok("token")
    override suspend fun refused(accountId: String, use: TokenUse) {}
}

class GraphSentBoxTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeGraphMailbox()
    private val box = GraphSentBox(GraphCalls(BoxTokens(), fake))

    private fun mail(remoteId: String? = "D1") = outgoing(tmp.newFile(), messageId = "<abc@example.test>", remoteId = remoteId)

    @Test fun outlookFound() {
        fake.add("sent", 1, id = "D1")
        assertEquals(Lookup.FOUND, runBlocking { box.find(mail()) })
    }

    @Test fun stillADraft() {
        fake.add("drafts", 1, id = "D1").also { fake.msgs.getValue(it).isDraft = true }
        assertEquals(Lookup.MISSING, runBlocking { box.find(mail()) })
    }

    @Test fun messageIdOutsideDrafts() {
        // The id changed on the way, the Message-ID did not.
        fake.add("sent", 1, id = "X9").also { fake.msgs.getValue(it).messageId = "<abc@example.test>" }
        assertEquals(Lookup.FOUND, runBlocking { box.find(mail()) })
    }

    @Test fun ownHeader() {
        // The id is gone and the Message-ID was changed by the server: only the own header is left.
        fake.add("sent", 1, id = "X9").also { fake.msgs.getValue(it).ownId = "abc" }
        assertEquals(Lookup.FOUND, runBlocking { box.find(mail()) })
        assertTrue(fake.log.contains("idsByOwnHeader"))
    }

    @Test fun nothingAtAll() {
        assertEquals(Lookup.MISSING, runBlocking { box.find(mail(remoteId = null)) })
    }

    @Test fun offlineIsUnknown() {
        fake.hook = { throw GraphUnavailableException(ConnectionTrouble.UNREACHABLE) }
        assertEquals(Lookup.UNKNOWN, runBlocking { box.find(mail()) })
    }

    @Test fun gmailAndOutlookNoCopy() {
        assertEquals(Filed.DONE, runBlocking { box.file(mail()) })
        assertTrue(fake.log.toString(), fake.log.isEmpty())
    }
}
