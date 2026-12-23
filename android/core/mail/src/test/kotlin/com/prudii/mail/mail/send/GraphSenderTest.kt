package com.prudii.mail.mail.send

import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.graph.FakeGraphMailbox
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.OkHttpGraphClient
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L

private class SenderTokens : TokenProvider {
    override suspend fun token(accountId: String, use: TokenUse): TokenResult = TokenResult.Ok("token")
    override suspend fun refused(accountId: String, use: TokenUse) {}
}

@RunWith(RobolectricTestRunner::class)
class GraphSenderTest {
    private val servers = mutableListOf<MockWebServer>()
    private val files = mutableListOf<File>()

    @After
    fun clean() {
        servers.forEach { it.close() }
        files.forEach { it.delete() }
    }

    private fun newServer() = MockWebServer().apply { start() }.also { servers += it }

    private fun wire(server: MockWebServer, httpsOnly: Boolean = false) =
        OkHttpGraphClient({ NOW }, server.url("/").toString().trimEnd('/'), httpsOnly) {}

    private fun sender(client: com.prudii.mail.mail.graph.GraphMailClient) = GraphSender(GraphCalls(SenderTokens(), client)) { NOW }

    private fun temp(size: Long, text: String? = null): File {
        val file = File.createTempFile("gsx", ".bin").also { files += it }
        if (text != null) file.writeText(text, Charsets.ISO_8859_1)
        if (size > file.length()) RandomAccessFile(file, "rw").use { it.setLength(size) }
        return file
    }

    private fun mail(
        sourceSize: Long = 100,
        sizes: List<Long> = emptyList(),
        remoteId: String? = null,
        ready: Boolean = false,
    ): OutgoingMail {
        val source = temp(sourceSize, "Message-ID: <1@example.test>\r\nBcc: hidden@example.test\r\n\r\nbody\r\n")
        val list = sizes.mapIndexed { i, n -> ComposedFile(temp(n), "file$i.bin", "application/octet-stream", null) }
        return OutgoingMail(
            "acc", "<1@example.test>", "me@example.test", listOf("a@example.test", "hidden@example.test"), listOf("hidden@example.test"),
            source, list, { it.write("SLIM\r\nBcc: hidden@example.test\r\n\r\nbody\r\n".toByteArray()) }, remoteId, ready,
        )
    }

    private class Steps(val log: MutableList<String> = mutableListOf(), val failRemote: Boolean = false) : SendSteps {
        var handedOver = 0
        override suspend fun remote(id: String?, ready: Boolean) {
            if (failRemote) throw java.io.IOException("disk")
            log += "remote:$id:$ready"
        }

        override suspend fun handOver() {
            handedOver++
            log += "handOver"
        }
    }

    private fun run(sender: GraphSender, mail: OutgoingMail, steps: Steps = Steps()) =
        runBlocking { withTimeout(30_000) { sender.send(mail, mail.messageId, steps) } }

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).build()
    private fun status(code: Int, vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(code).body("{}").apply { headers.forEach { addHeader(it.first, it.second) } }.build()

    private val empty get() = json("""{"value":[]}""")
    private val created get() = json("""{"id":"D1"}""", 201)

    private fun RecordedRequest.text() = body?.utf8().orEmpty()

    // ---- tests ----

    @Test
    fun lostAnswer() {
        // Cut after the request was read, and cut before it was read.
        for (afterRead in listOf(true, false)) {
            val server = newServer()
            server.enqueue(empty)
            server.enqueue(created)
            val cut = MockResponse.Builder()
            if (afterRead) cut.onResponseStart(SocketEffect.CloseSocket()) else cut.onRequestStart(SocketEffect.CloseSocket())
            server.enqueue(cut.build())
            // A repeated request would find this and say Sent.
            server.enqueue(status(202))
            val steps = Steps()
            assertEquals(SendResult.Unclear, run(sender(wire(server)), mail(), steps))
            assertEquals(1, steps.handedOver)
            val paths = generateSequence { server.takeRequestOrNull() }.map { it.url.encodedPath }.toList()
            assertEquals(afterRead.toString() + paths, 1, paths.count { it.endsWith("/send") })
        }
    }

    private fun MockWebServer.takeRequestOrNull(): RecordedRequest? = takeRequest(50, TimeUnit.MILLISECONDS)

    @Test
    fun idBeforeSend() {
        val box = FakeGraphMailbox()
        val steps = Steps(box.log)
        assertEquals(SendResult.Sent, run(sender(box), mail(), steps))
        val order = box.log.filter { it == "createDraft" || it.startsWith("remote:") || it == "handOver" || it == "send" }
        assertEquals(listOf("createDraft", "remote:d1:true", "handOver", "send"), order)
    }

    @Test
    fun smallAndLarge() {
        // 2 MB: the whole mail, in base64, one request
        var server = newServer()
        server.enqueue(empty)
        server.enqueue(created)
        server.enqueue(status(202))
        assertEquals(SendResult.Sent, run(sender(wire(server)), mail(sourceSize = 2_000_000)))
        server.takeRequest()
        val create = server.takeRequest()
        assertEquals("/v1.0/me/messages", create.url.encodedPath)
        assertEquals("text/plain", create.headers["Content-Type"]?.substringBefore(';'))
        val decoded = Base64.getMimeDecoder().decode(create.text())
        assertEquals(2_000_000, decoded.size)
        assertTrue(String(decoded, Charsets.ISO_8859_1).contains("Bcc: hidden@example.test"))
        assertEquals("/v1.0/me/messages/D1/send", server.takeRequest().url.encodedPath)

        // 10 MB in three files, one of 6 MB
        server = newServer()
        val session = server.url("/upload/one?authtoken=SECRET").toString()
        server.enqueue(empty)
        server.enqueue(created)
        server.enqueue(json("{}", 201)) // 2 MB direct
        server.enqueue(json("""{"uploadUrl":"$session"}""", 201))
        server.enqueue(json("""{"nextExpectedRanges":["3932160"]}"""))
        server.enqueue(status(201))
        server.enqueue(json("{}", 201)) // 2 MB direct
        server.enqueue(status(202))
        val steps = Steps()
        val big = mail(sourceSize = 4_000_000, sizes = listOf(2_000_000, 6_000_000, 2_000_000))
        assertEquals(SendResult.Sent, run(sender(wire(server)), big, steps))
        assertEquals(listOf("remote:D1:false", "remote:D1:true", "handOver"), steps.log)
        val requests = generateSequence { server.takeRequestOrNull() }.toList()
        assertEquals(8, requests.size)
        val slim = String(Base64.getMimeDecoder().decode(requests[1].text()), Charsets.ISO_8859_1)
        assertTrue(slim.startsWith("SLIM"))
        assertTrue(slim.contains("Bcc: hidden@example.test"))
        assertEquals("/v1.0/me/messages/D1/attachments", requests[2].url.encodedPath)
        assertTrue(requests[2].text().contains("fileAttachment"))
        assertEquals("/v1.0/me/messages/D1/attachments/createUploadSession", requests[3].url.encodedPath)
        assertTrue(requests[3].text().contains("6000000"))
        assertEquals("bytes 0-3932159/6000000", requests[4].headers["Content-Range"])
        assertEquals("bytes 3932160-5999999/6000000", requests[5].headers["Content-Range"])
        assertEquals(3_932_160L, requests[4].body?.size?.toLong())
        assertEquals("PUT", requests[4].method)
        assertEquals("/v1.0/me/messages/D1/attachments", requests[6].url.encodedPath)
        assertEquals("/v1.0/me/messages/D1/send", requests[7].url.encodedPath)
    }

    @Test
    fun draftDeletedElsewhere() {
        // gone: a new draft, one mail
        var box = FakeGraphMailbox()
        var steps = Steps()
        assertEquals(SendResult.Sent, run(sender(box), mail(remoteId = "d9", ready = true), steps))
        assertEquals(1, box.sent.size)
        assertEquals("remote:null:false", steps.log.first())
        // already sent: nothing is sent again
        box = FakeGraphMailbox()
        box.add("sent", 0L, id = "d9")
        steps = Steps()
        assertEquals(SendResult.Sent, run(sender(box), mail(remoteId = "d9", ready = true), steps))
        assertTrue(box.sent.isEmpty())
        assertEquals(0, steps.handedOver)
        // still a draft: sent as it is, no new one
        box = FakeGraphMailbox()
        box.add("drafts", 0L, id = "d9")
        box.msgs.getValue("d9").isDraft = true
        assertEquals(SendResult.Sent, run(sender(box), mail(remoteId = "d9", ready = true)))
        assertEquals(listOf("d9"), box.sent)
        assertFalse(box.log.contains("createDraft"))
    }

    @Test
    fun appDiedWhileUploading() {
        val box = FakeGraphMailbox()
        box.add("drafts", 0L, id = "old")
        box.msgs.getValue("old").isDraft = true
        val steps = Steps()
        assertEquals(SendResult.Sent, run(sender(box), mail(remoteId = "old", ready = false), steps))
        assertFalse(box.msgs.containsKey("old"))
        assertEquals(1, box.sent.size)
        assertEquals("remote:null:false", steps.log.first())
    }

    @Test
    fun aStateWithoutIsDraftIsNoAnswer() {
        val server = newServer()
        server.enqueue(json("""{"parentFolderId":"F1"}"""))
        assertEquals(SendResult.Later(false), run(sender(wire(server)), mail(remoteId = "d9", ready = true)))
        assertEquals(1, server.requestCount)
        val other = newServer()
        other.enqueue(json("""{"value":[{"id":"A","parentFolderId":"F1"}]}"""))
        assertEquals(SendResult.Later(false), run(sender(wire(other)), mail()))
        assertEquals(1, other.requestCount)
    }

    @Test
    fun anUntrustedDraftThatIsNoDraftIsNotDeleted() {
        val box = FakeGraphMailbox()
        box.add("sent", 0L, id = "old")
        box.msgs.getValue("old").messageId = "<1@example.test>"
        assertEquals(SendResult.Sent, run(sender(box), mail(remoteId = "old", ready = false)))
        assertFalse(box.changes.contains("delete"))
        assertTrue(box.sent.isEmpty())
    }

    @Test
    fun anErrorOfTheStepsIsLaterNotAThrow() {
        val box = FakeGraphMailbox()
        val steps = Steps(failRemote = true)
        assertEquals(SendResult.Later(false), run(sender(box), mail(), steps))
        assertTrue(box.sent.isEmpty())
    }

    @Test
    fun lostDraftAnswer() {
        val box = FakeGraphMailbox()
        box.loseAnswerOf = "createDraft"
        val mail = mail()
        assertTrue(run(sender(box), mail) is SendResult.Later)
        assertEquals(1, box.msgs.size)
        assertEquals(SendResult.Sent, run(sender(box), mail))
        assertEquals(1, box.sent.size)
        // the first draft is gone, only the sent one is left
        assertEquals(1, box.msgs.size)
        assertFalse(box.msgs.getValue(box.sent.single()).isDraft)
    }

    private fun resultOf(vararg answers: MockResponse, before: Boolean): SendResult {
        val server = newServer()
        server.enqueue(empty)
        if (before) {
            answers.forEach { server.enqueue(it) }
        } else {
            server.enqueue(created)
            answers.forEach { server.enqueue(it) }
        }
        return run(sender(wire(server)), mail())
    }

    @Test
    fun answers() {
        // Before the hand-over
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), resultOf(status(400), before = true))
        assertEquals(SendResult.Refused(OutboxReason.TOO_LARGE), resultOf(status(413), before = true))
        assertEquals(SendResult.Later(false), resultOf(status(500), before = true))
        assertEquals(SendResult.Later(false), resultOf(status(503), before = true))
        assertEquals(SendResult.Later(false, NOW + 30_000), resultOf(status(429, "Retry-After" to "30"), before = true))
        assertEquals(SendResult.NeedsLogin, resultOf(status(401), status(401), before = true))
        val cut = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        // There was a connection, so it counts as an attempt.
        assertEquals(SendResult.Later(false), resultOf(cut, cut, cut, cut, before = true))
        for (code in listOf(408, 409, 412, 423)) {
            assertEquals("code $code", SendResult.Later(false), resultOf(status(code), before = true))
        }
        // At the hand-over
        assertEquals(SendResult.Sent, resultOf(status(202), before = false))
        assertEquals(SendResult.Later(false, NOW + 7_000), resultOf(status(429, "Retry-After" to "7"), before = false))
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), resultOf(status(400), before = false))
        assertEquals(SendResult.Refused(OutboxReason.REJECTED), resultOf(status(403), before = false))
        assertEquals(SendResult.Refused(OutboxReason.TOO_LARGE), resultOf(status(413), before = false))
        for (code in listOf(200, 204, 404, 409, 500, 502, 503, 504)) {
            assertEquals("code $code", SendResult.Unclear, resultOf(status(code), before = false))
        }
        // 401 twice: still Unclear, never "not sent"
        assertEquals(SendResult.Unclear, resultOf(status(401), status(401), before = false))
    }

    @Test
    fun onlyWithoutAConnectionItIsOffline() {
        val server = newServer()
        val client = wire(server)
        server.close()
        assertEquals(SendResult.Later(true), run(sender(client), mail()))
        // A mail file that cannot be read is no missing network: it must not be tried for ever.
        val other = newServer()
        other.enqueue(empty)
        other.enqueue(created)
        val mail = mail()
        mail.source.delete()
        assertEquals(SendResult.Later(false), run(sender(wire(other)), mail))
    }

    @Test
    fun aFileIsNeverAddedTwice() {
        val server = newServer()
        server.enqueue(empty)
        server.enqueue(created)
        // OkHttp repeats a request after 408 on its own, unless told otherwise.
        server.enqueue(status(408))
        server.enqueue(json("{}", 201))
        server.enqueue(status(202))
        assertEquals(SendResult.Later(false), run(sender(wire(server)), mail(sourceSize = 3_000_001, sizes = listOf(10))))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun cancelledAtTheHandOverIsUnclear() {
        val server = newServer()
        server.enqueue(empty)
        server.enqueue(created)
        server.enqueue(MockResponse.Builder().code(202).headersDelay(10, TimeUnit.SECONDS).build())
        val mail = mail()
        var result: SendResult? = null
        runBlocking {
            val job = async(Dispatchers.Default) { result = sender(wire(server)).send(mail, mail.messageId, Steps()) }
            repeat(3) { server.takeRequest(10, TimeUnit.SECONDS) }
            job.cancelAndJoin()
        }
        assertEquals(SendResult.Unclear, result)
    }

    @Test
    fun uploadWithoutToken() {
        // https only: an http address is refused, nothing is asked of it
        var server = newServer()
        server.enqueue(empty)
        server.enqueue(created)
        server.enqueue(json("""{"uploadUrl":"${server.url("/upload/x?authtoken=SECRET")}"}""", 201))
        assertEquals(
            SendResult.Refused(OutboxReason.REJECTED),
            run(sender(wire(server, httpsOnly = true)), mail(sourceSize = 4_000_000, sizes = listOf(3_500_000))),
        )
        val asked = generateSequence { server.takeRequestOrNull() }.map { it.url.encodedPath }.toList()
        assertFalse(asked.toString(), asked.any { it.startsWith("/upload") })

        // the address of a session gets no Authorization, the Graph requests do
        server = newServer()
        val url = server.url("/upload/x?authtoken=SECRET").toString()
        server.enqueue(empty)
        server.enqueue(created)
        server.enqueue(json("""{"uploadUrl":"$url"}""", 201))
        server.enqueue(status(201))
        server.enqueue(status(202))
        assertEquals(SendResult.Sent, run(sender(wire(server)), mail(sourceSize = 4_000_000, sizes = listOf(3_500_000))))
        val all = generateSequence { server.takeRequestOrNull() }.toList()
        val put = all.single { it.method == "PUT" }
        assertNull(put.headers["Authorization"])
        assertEquals("bytes 0-3499999/3500000", put.headers["Content-Range"])
        assertEquals("Bearer token", all.first { it.method == "POST" }.headers["Authorization"])
    }
}
