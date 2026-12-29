package com.prudii.mail.mail.graph

import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okio.Buffer
import org.json.JSONObject
import com.prudii.mail.data.MailFlags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class GraphClientTest {
    private val server = MockWebServer().apply { start() }
    private val other = MockWebServer().apply { start() }
    private val canceled = CompletableDeferred<Unit>()
    private val client = OkHttpGraphClient(
        clock = { 1_700_000_000_000 },
        baseUrl = server.url("/").toString().trimEnd('/'),
        configure = {
            eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    canceled.complete(Unit)
                }
            })
        },
    )

    @After
    fun stop() {
        server.close()
        other.close()
    }

    private fun json(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun fail(code: Int, body: String = "{}", vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build()

    @Test
    fun theFirstRequestAsksOnlyForNewIds() = runBlocking {
        server.enqueue(json("""{"value":[],"@odata.deltaLink":"x"}"""))
        client.inboxDelta("t", null)
        val request = server.takeRequest()
        assertEquals("/v1.0/me/mailFolders/inbox/messages/delta", request.url.encodedPath)
        assertEquals("created", request.url.queryParameter("changeType"))
        assertEquals("id", request.url.queryParameter("\$select"))
        assertEquals("receivedDateTime ge 2023-11-14T22:13:20Z", request.url.queryParameter("\$filter"))
        assertEquals("Bearer t", request.headers["Authorization"])
        assertEquals("odata.maxpagesize=100", request.headers["Prefer"])
    }

    @Test
    fun aPageIsRead() = runBlocking {
        server.enqueue(
            json(
                """{"value":[{"id":"a"},{"id":"b"},{"id":"c","@removed":{"reason":"deleted"}}],
                    "@odata.nextLink":"${server.url("/next")}"}""",
            ),
        )
        val page = client.inboxDelta("t", null)
        assertEquals(DeltaPage(listOf("a", "b"), listOf("c"), server.url("/next").toString(), null), page)
    }

    @Test
    fun aLinkIsFollowedAsIs() = runBlocking {
        server.enqueue(json("""{"value":[],"@odata.deltaLink":"d"}"""))
        val page = client.inboxDelta("t", server.url("/v1.0/step?skiptoken=1").toString())
        assertEquals("d", page.deltaLink)
        assertEquals("/v1.0/step?skiptoken=1", server.takeRequest().target)
    }

    @Test
    fun errorsAreToldApart() = runBlocking {
        server.enqueue(fail(401))
        assertThrows(GraphLoginException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        server.enqueue(fail(410))
        assertThrows(DeltaExpiredException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        server.enqueue(fail(400, """{"error":{"code":"syncStateNotFound"}}"""))
        assertThrows(DeltaExpiredException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        server.enqueue(fail(429, headers = arrayOf("Retry-After" to "10")))
        val busy = assertThrows(GraphBusyException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        assertEquals(10L, busy.retryAfterSeconds)
        server.enqueue(fail(429))
        val busy2 = assertThrows(GraphBusyException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        assertNull(busy2.retryAfterSeconds)
        server.enqueue(fail(500))
        val down = assertThrows(GraphUnavailableException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        assertEquals(ConnectionTrouble.SERVER, down.trouble)
    }

    @Test
    fun theErrorCodeIsReadWithoutCase() = runBlocking {
        server.enqueue(fail(400, """{"error":{"code":"SyncStateNotFound"}}"""))
        Unit.also { assertThrows(DeltaExpiredException::class.java) { runBlocking { client.inboxDelta("t", null) } } }
    }

    @Test
    fun aFlagOnlyItemIsPartial() = runBlocking {
        server.enqueue(
            json("""{"value":[{"id":"m1","isRead":true,"parentFolderId":"f1"},{"id":"m2","subject":"s","isRead":false}],"@odata.deltaLink":"d"}"""),
        )
        val mails = client.delta("t", "f1", null, 1_700_000_000_000).mails.map { it.mail }
        assertTrue(mails[0].partial)
        assertTrue(mails[0].hasRead)
        assertFalse(mails[0].hasStar)
        assertFalse(mails[1].partial)
        assertTrue(mails[1].hasStar)
    }

    @Test
    fun jsonNullIsNoText() = runBlocking {
        server.enqueue(
            json(
                """{"value":[{"id":"m1","subject":null,"from":{"emailAddress":{"name":null,"address":null}},"internetMessageId":null,
                "receivedDateTime":"2023-11-14T22:13:20Z","body":{"contentType":"text","content":null},"parentFolderId":null}],"@odata.deltaLink":"d"}""",
            ),
        )
        val mail = client.delta("t", "f1", null, 1_700_000_000_000).mails.single()
        assertEquals("", mail.mail.subject)
        assertEquals("", mail.mail.fromName)
        assertEquals("", mail.mail.fromAddress)
        assertNull(mail.mail.messageId)
        assertEquals("", mail.mail.text)
        assertEquals("f1", mail.folderId)
    }

    @Test
    fun aLoginPageOfTheWifiIsNoAnswer() = runBlocking {
        server.enqueue(json("<html>log in to the wifi</html>"))
        val e = assertThrows(GraphUnavailableException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        assertEquals(ConnectionTrouble.SERVER, e.trouble)
    }

    @Test
    fun theTokenOnlyGoesToGraph() = runBlocking {
        // A foreign host (here: another port).
        assertThrows(GraphUnavailableException::class.java) {
            runBlocking { client.inboxDelta("t", other.url("/x").toString()) }
        }
        // A redirect there.
        server.enqueue(fail(302, headers = arrayOf("Location" to other.url("/y").toString())))
        assertThrows(GraphUnavailableException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        // The real client refuses plain http and other hosts before any request.
        val real = OkHttpGraphClient { 0 }
        assertThrows(GraphUnavailableException::class.java) {
            runBlocking { real.inboxDelta("t", "http://graph.microsoft.com/v1.0/x") }
        }
        assertThrows(GraphUnavailableException::class.java) {
            runBlocking { real.inboxDelta("t", "https://graph.microsoft.com.evil.example/v1.0/x") }
        }
        assertEquals(0, other.requestCount)
    }

    @Test
    fun aHugeAnswerIsNoAnswer() = runBlocking {
        server.enqueue(json("""{"value":[],"pad":"${"x".repeat(2 shl 20)}"}"""))
        val e = assertThrows(GraphUnavailableException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        assertEquals(ConnectionTrouble.SERVER, e.trouble)
    }

    @Test
    fun cancellingEndsTheRequest() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).headersDelay(30, TimeUnit.SECONDS).build())
        val job = async(start = CoroutineStart.UNDISPATCHED) { client.inboxDelta("t", null) }
        server.takeRequest()
        job.cancelAndJoin()
        assertTrue(canceled.isCompleted || kotlinx.coroutines.withTimeoutOrNull(5000) { canceled.await() } != null)
    }

    // ---- mail client ----

    private val immutable = "IdType=\"ImmutableId\""

    private val oneMail = """{"id":"m1","subject":"S1","from":{"emailAddress":{"name":"Nora","address":"nora@example.test"}},
        "toRecipients":[{"emailAddress":{"address":"to@example.test"}}],"ccRecipients":[{"emailAddress":{"address":"cc@example.test"}}],
        "receivedDateTime":"2023-11-14T22:13:20Z","isRead":false,"flag":{"flagStatus":"flagged"},"hasAttachments":false,
        "internetMessageId":"<m1@example.test>","body":{"contentType":"html","content":"<p>Hello</p>"},"parentFolderId":"f1"}"""

    private fun bigBody(bytes: Long) = MockResponse.Builder().code(200)
        .body(Buffer().apply { write(ByteArray(bytes.toInt()) { 'x'.code.toByte() }) }).build()

    @Test
    fun everyRequestAsksForImmutableIds() = runBlocking {
        server.enqueue(json("""{"value":[]}"""))
        client.folders("t")
        server.enqueue(json("""{"id":"i1"}"""))
        client.wellKnown("t", listOf("inbox"))
        server.enqueue(json("""{"value":[${oneMail.replace("\"hasAttachments\":false", "\"hasAttachments\":true")}],"@odata.deltaLink":"d"}"""))
        server.enqueue(json("""{"responses":[{"id":"0","status":200,"body":{"value":[]}}]}"""))
        client.delta("t", "f1", null, 1_700_000_000_000)
        server.enqueue(json("""{"value":[]}"""))
        client.older("t", "f1", 1_700_000_000_000, 200, null)
        server.enqueue(json("""{"responses":[{"id":"0","status":200,"body":{"parentFolderId":"f1","isRead":true,"flag":{"flagStatus":"notFlagged"}}}]}"""))
        client.places("t", listOf("m1"))
        server.enqueue(json("{}"))
        client.setRead("t", "m1", true)
        server.enqueue(json("{}"))
        client.setStarred("t", "m1", true)
        server.enqueue(json("""{"id":"m2"}"""))
        client.move("t", "m1", "f2")
        server.enqueue(fail(204, ""))
        client.delete("t", "m1")
        assertEquals(10, server.requestCount)
        var parts = 0
        repeat(10) {
            val request = server.takeRequest()
            assertTrue(request.target, request.headers.values("Prefer").joinToString(",").contains(immutable))
            if (request.url.encodedPath.endsWith("/\$batch")) {
                val list = JSONObject(request.body!!.utf8()).getJSONArray("requests")
                for (i in 0 until list.length()) {
                    parts++
                    assertEquals(immutable, list.getJSONObject(i).getJSONObject("headers").getString("Prefer"))
                }
            }
        }
        assertEquals(2, parts)
    }

    @Test
    fun firstPageQuery() = runBlocking {
        server.enqueue(json("""{"value":[],"@odata.nextLink":"${server.url("/v1.0/step?\$skiptoken=1")}"}"""))
        val page = client.delta("t", "f1", null, 1_700_000_000_000)
        val first = server.takeRequest()
        assertEquals("/v1.0/me/mailFolders/f1/messages/delta", first.url.encodedPath)
        assertEquals("receivedDateTime ge 2023-11-14T22:13:20Z", first.url.queryParameter("\$filter"))
        assertEquals("receivedDateTime desc", first.url.queryParameter("\$orderby"))
        assertTrue(first.headers.values("Prefer").joinToString(",").contains("odata.maxpagesize=25"))
        assertEquals("Bearer t", first.headers["Authorization"])
        server.enqueue(json("""{"value":[],"@odata.deltaLink":"d"}"""))
        val second = client.delta("t", "f1", page.nextLink, 0)
        assertEquals("d", second.deltaLink)
        val follow = server.takeRequest()
        assertEquals("/v1.0/step?\$skiptoken=1", follow.target)
        assertTrue(follow.headers.values("Prefer").joinToString(",").contains(immutable))
        assertTrue(follow.headers.values("Prefer").joinToString(",").contains("odata.maxpagesize=25"))
    }

    @Test
    fun bigPageFallsBack() = runBlocking {
        server.enqueue(bigBody((16L shl 20) + 1))
        server.enqueue(json("""{"value":[],"@odata.deltaLink":"d"}"""))
        assertEquals("d", client.delta("t", "f1", null, 1_700_000_000_000).deltaLink)
        val first = server.takeRequest()
        val retry = server.takeRequest()
        assertEquals(first.target, retry.target)
        assertTrue(first.headers.values("Prefer").joinToString(",").contains("odata.maxpagesize=25"))
        assertTrue(retry.headers.values("Prefer").joinToString(",").contains("odata.maxpagesize=1"))
        server.enqueue(bigBody((16L shl 20) + 1))
        server.enqueue(bigBody((32L shl 20) + 1))
        val e = assertThrows(GraphUnavailableException::class.java) {
            runBlocking { client.delta("t", "f1", null, 1_700_000_000_000) }
        }
        assertEquals(ConnectionTrouble.SERVER, e.trouble)
    }

    @Test
    fun foreignLinkRefused() = runBlocking {
        server.enqueue(json("""{"value":[],"@odata.nextLink":"${other.url("/v1.0/x")}"}"""))
        val page = client.delta("t", "f1", null, 0)
        assertThrows(GraphUnavailableException::class.java) {
            runBlocking { client.delta("t", "f1", page.nextLink, 0) }
        }
        assertThrows(GraphUnavailableException::class.java) {
            runBlocking { client.older("t", "f1", 0, 200, other.url("/v1.0/y").toString()) }
        }
        assertEquals(0, other.requestCount)
    }

    @Test
    fun parsesMail() = runBlocking {
        val bare = """{"id":"m2","receivedDateTime":"2023-11-14T22:13:21Z","isRead":true,"flag":{"flagStatus":"notFlagged"},
            "hasAttachments":false,"body":{"contentType":"text","content":"plain words"},"parentFolderId":"f1"}"""
        server.enqueue(json("""{"value":[$oneMail,$bare,{"id":"m3","@removed":{"reason":"deleted"}}],"@odata.deltaLink":"d"}"""))
        val page = client.delta("t", "f1", null, 0)
        assertEquals(listOf("m3"), page.removedIds)
        val a = page.mails[0]
        assertEquals("f1", a.folderId)
        assertEquals("m1", a.mail.remoteId)
        assertEquals("<m1@example.test>", a.mail.messageId)
        assertEquals("S1", a.mail.subject)
        assertEquals("Nora", a.mail.fromName)
        assertEquals("nora@example.test", a.mail.fromAddress)
        assertEquals("to@example.test, cc@example.test", a.mail.recipients)
        assertEquals(1_700_000_000_000, a.mail.receivedAt)
        assertEquals(MailFlags(read = false, starred = true), a.mail.flags)
        assertEquals("<p>Hello</p>", a.mail.html)
        assertTrue(a.mail.text.contains("Hello"))
        val b = page.mails[1].mail
        assertEquals("", b.subject)
        assertEquals("", b.fromAddress)
        assertEquals("", b.fromName)
        assertNull(b.messageId)
        assertNull(b.html)
        assertEquals("plain words", b.text)
        assertEquals(MailFlags(read = true, starred = false), b.flags)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun graphHeaders() = runBlocking {
        val withHeaders = oneMail.replace(
            "\"parentFolderId\":\"f1\"",
            """"conversationId":"conv-1","replyTo":[{"emailAddress":{"address":"reply@example.test"}}],
            "parentFolderId":"f1","internetMessageHeaders":[
            {"name":"References","value":"<a@example.test>\r\n <b@example.test>"},
            {"name":"In-Reply-To","value":"<b@example.test>"},
            {"name":"Authentication-Results","value":"mx.example.test; spf=pass"},
            {"name":"X-Other","value":"dropped"},{"name":"List-Id","value":"<l.example.test>"}]""",
        )
        val without = """{"id":"m2","subject":"S2","receivedDateTime":"2023-11-14T22:13:21Z","isRead":true,"flag":{"flagStatus":"notFlagged"},
            "hasAttachments":false,"body":{"contentType":"text","content":"x"},"parentFolderId":"f1"}"""
        server.enqueue(json("""{"value":[$withHeaders,$without],"@odata.deltaLink":"d"}"""))
        val page = client.delta("t", "f1", null, 0)
        val a = page.mails[0].mail
        assertEquals("conv-1", a.serverThreadId)
        assertEquals(listOf("reply@example.test"), a.replyTo)
        assertEquals(listOf("<a@example.test>", "<b@example.test>"), a.references)
        assertEquals("<b@example.test>", a.inReplyTo)
        assertEquals(mapOf("authentication-results" to "mx.example.test; spf=pass", "list-id" to "<l.example.test>"), a.headers)
        val b = page.mails[1].mail
        assertEquals("S2", b.subject)
        assertNull(b.serverThreadId)
        assertTrue(b.references.isEmpty() && b.replyTo.isEmpty() && b.headers.isEmpty())
        assertNull(b.inReplyTo)
        val select = server.takeRequest().url.queryParameter("\$select")!!
        assertTrue(select, listOf("conversationId", "replyTo", "internetMessageHeaders").all { it in select.split(',') })
    }

    @Test
    fun graphInline() = runBlocking {
        val html = oneMail.replace("<p>Hello</p>", "<img src=\\\"cid:logo1@example.test\\\">")
        server.enqueue(json("""{"value":[$html],"@odata.deltaLink":"d"}"""))
        server.enqueue(
            json(
                """{"responses":[{"id":"0","status":200,"body":{"value":[
                {"id":"att-1","name":"logo.png","size":800,"isInline":true,"contentType":"image/png","contentId":"<logo1@example.test>"},
                {"id":"att-2","name":"a.pdf","size":10,"isInline":false,"contentType":"application/pdf"}]}}]}""",
            ),
        )
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(listOf("att-1"), mail.inlineParts.map { it.part })
        assertEquals("logo1@example.test", mail.inlineParts.single().contentId)
        assertEquals("image/png", mail.inlineParts.single().mime)
        assertEquals(listOf("a.pdf"), mail.attachments.map { it.name })
        assertEquals("att-2", mail.attachments.single().part)
        assertEquals("application/pdf", mail.attachments.single().mime)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun graphInlineWithoutReferenceIsKept() = runBlocking {
        // hasAttachments does not count inline pictures: the picture in the text is reason enough to ask.
        val html = oneMail.replace("<p>Hello</p>", "<img src=\\\"blob:https://example.test/1\\\" alt=\\\"image001.png\\\">")
        server.enqueue(json("""{"value":[$html],"@odata.deltaLink":"d"}"""))
        server.enqueue(
            json(
                """{"responses":[{"id":"0","status":200,"body":{"value":[
                {"id":"att-1","name":"image001.png","size":800,"isInline":true,"contentType":"image/png"},
                {"id":"att-2","name":"b.png","size":9,"isInline":true,"contentType":"image/png","contentId":"<b%40example.test>"},
                {"id":"att-3","name":"a.pdf","size":10,"isInline":false,"contentType":"application/pdf"}]}}]}""",
            ),
        )
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(listOf("att-1", "att-2"), mail.inlineParts.map { it.part })
        assertEquals(listOf("att-3"), mail.attachments.map { it.part })
    }

    @Test
    fun graphRefusedPartListIsAskedAgainWithoutContentId() = runBlocking {
        server.enqueue(json("""{"value":[${oneMail.replace("\"hasAttachments\":false", "\"hasAttachments\":true")}],"@odata.deltaLink":"d"}"""))
        server.enqueue(json("""{"responses":[{"id":"0","status":400,"body":{"error":{"code":"RequestBroken","message":"secret text"}}}]}"""))
        server.enqueue(json("""{"responses":[{"id":"0","status":200,"body":{"value":[{"id":"att-2","name":"a.pdf","size":10,"isInline":false,"contentType":"application/pdf"}]}}]}"""))
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(listOf("att-2"), mail.attachments.map { it.part })
        server.takeRequest()
        assertTrue(JSONObject(server.takeRequest().body!!.utf8()).toString().contains("contentId"))
        assertTrue(!JSONObject(server.takeRequest().body!!.utf8()).toString().contains("contentId"))
    }

    @Test
    fun graphPartListRefusedTwiceDoesNotStopTheFolder() = runBlocking {
        server.enqueue(json("""{"value":[${oneMail.replace("\"hasAttachments\":false", "\"hasAttachments\":true")}],"@odata.deltaLink":"d"}"""))
        repeat(2) { server.enqueue(json("""{"responses":[{"id":"0","status":400,"body":{"error":{"code":"RequestBroken"}}}]}""")) }
        val page = client.delta("t", "f1", null, 0)
        assertEquals(1, page.mails.size)
        assertTrue(page.mails[0].mail.attachments.isEmpty())
        // Not silently: the row is marked, so that the store keeps it incomplete and opening it asks again.
        assertTrue(page.mails[0].mail.partsMissing)
    }

    /**
     * Graph as it answers: the collection is typed as the base type attachment, so a bare contentId in $select is a 400
     * (the property exists on microsoft.graph.fileAttachment only); with the type cast the list comes, contentId included.
     */
    private fun strictGraph(batches: MutableList<String>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath.endsWith("/\$batch")) {
                    val requests = JSONObject(request.body!!.utf8()).getJSONArray("requests")
                    val answers = org.json.JSONArray()
                    for (i in 0 until requests.length()) {
                        val url = requests.getJSONObject(i).getString("url")
                        batches += url
                        val select = url.substringAfter("\$select=").split(',')
                        val answer = JSONObject().put("id", requests.getJSONObject(i).getString("id"))
                        if ("contentId" in select) {
                            answer.put("status", 400).put("body", JSONObject("""{"error":{"code":"RequestBroken","message":"Could not find a property named 'contentId' on type 'microsoft.graph.attachment'."}}"""))
                        } else {
                            val withId = "microsoft.graph.fileAttachment/contentId" in select
                            val inline = JSONObject("""{"id":"att-1","name":"logo.png","size":800,"isInline":true,"contentType":"image/png"}""")
                            if (withId) inline.put("contentId", "<logo1@example.test>")
                            answer.put("status", 200).put("body", JSONObject().put("value", org.json.JSONArray().put(inline)
                                .put(JSONObject("""{"id":"att-2","name":"a.pdf","size":10,"isInline":false,"contentType":"application/pdf"}"""))))
                        }
                        answers.put(answer)
                    }
                    return json(JSONObject().put("responses", answers).toString())
                }
                val html = oneMail.replace("<p>Hello</p>", "<img src=\\\"cid:logo1@example.test\\\">")
                return json("""{"value":[$html],"@odata.deltaLink":"d"}""")
            }
        }
    }

    @Test
    fun graphPartListIsAskedWithTheTypeCastAndComesAtOnce() = runBlocking {
        val asked = mutableListOf<String>()
        strictGraph(asked)
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(1, asked.size)
        assertTrue(asked.single(), "microsoft.graph.fileAttachment/contentId" in asked.single().substringAfter("\$select=").split(','))
        assertEquals("logo1@example.test", mail.inlineParts.single().contentId)
        assertEquals(listOf("att-2"), mail.attachments.map { it.part })
        assertFalse(mail.partsMissing)
    }

    @Test
    fun aListThatCameOnlyWithoutContentIdIsMarkedBecauseItHasInlineParts() = runBlocking {
        // The old, bare request is refused by the strict fake: the second ask (without contentId) saves the files only.
        val asked = mutableListOf<String>()
        strictGraph(asked)
        val old = object : Dispatcher() {
            val inner = server.dispatcher
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Graph in doubt: it refuses also the cast.
                val body = request.body?.utf8().orEmpty()
                return if ("fileAttachment" in body) json("""{"responses":[{"id":"0","status":400,"body":{"error":{"code":"RequestBroken"}}}]}""") else inner.dispatch(request)
            }
        }
        server.dispatcher = old
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(listOf("att-2"), mail.attachments.map { it.part })
        assertEquals(listOf("att-1"), mail.inlineParts.map { it.part })
        assertTrue(mail.partsMissing)
    }

    @Test
    fun aRefusalNamesGraphsErrorCodeButNoText() = runBlocking {
        server.enqueue(fail(400, """{"error":{"code":"ErrorInvalidRequest","message":"a@example.test"}}"""))
        val e = assertThrows(GraphRefusedException::class.java) { runBlocking { client.delta("t", "f1", null, 0) } }
        assertEquals("ErrorInvalidRequest", e.graphCode)
        server.enqueue(fail(400, """{"error":{"code":"has space or @","message":"x"}}"""))
        val odd = assertThrows(GraphRefusedException::class.java) { runBlocking { client.delta("t", "f1", null, 0) } }
        assertEquals(null, odd.graphCode)
    }

    @Test
    fun graphItemAttachment() = runBlocking {
        server.enqueue(json("""{"value":[${oneMail.replace("\"hasAttachments\":false", "\"hasAttachments\":true")}],"@odata.deltaLink":"d"}"""))
        server.enqueue(
            json(
                """{"responses":[{"id":"0","status":200,"body":{"value":[
                {"@odata.type":"#microsoft.graph.itemAttachment","id":"att-9","name":"Forwarded","isInline":false}]}}]}""",
            ),
        )
        val mail = client.delta("t", "f1", null, 0).mails[0].mail
        assertEquals(listOf("Forwarded"), mail.attachments.map { it.name })
        assertEquals("att-9", mail.attachments.single().part)
    }

    @Test
    fun attachmentNamesComeByBatch() = runBlocking {
        server.enqueue(json("""{"value":[${oneMail.replace("\"hasAttachments\":false", "\"hasAttachments\":true")}],"@odata.deltaLink":"d"}"""))
        server.enqueue(
            json(
                """{"responses":[{"id":"0","status":200,"body":{"value":[{"name":"a.pdf","size":10,"isInline":false},{"name":"i.png","size":1,"isInline":true}]}}]}""",
            ),
        )
        val page = client.delta("t", "f1", null, 0)
        assertEquals(listOf("a.pdf"), page.mails[0].mail.attachments.map { it.name })
        assertEquals(10L, page.mails[0].mail.attachments[0].bytes)
    }

    @Test
    fun foldersWithChildren() = runBlocking {
        server.enqueue(
            json(
                """{"value":[{"id":"inbox1","displayName":"In","parentFolderId":"root","totalItemCount":5,"unreadItemCount":2,"childFolderCount":1},
                {"@odata.type":"#microsoft.graph.mailSearchFolder","id":"s1","displayName":"Search","parentFolderId":"root","totalItemCount":0,"unreadItemCount":0,"childFolderCount":0}],
                "@odata.nextLink":"${server.url("/v1.0/me/mailFolders?\$skiptoken=2")}"}""",
            ),
        )
        server.enqueue(
            json("""{"value":[{"id":"arch","displayName":"Arch","parentFolderId":"root","totalItemCount":1,"unreadItemCount":0,"childFolderCount":0}]}"""),
        )
        server.enqueue(
            json("""{"value":[{"id":"kid","displayName":"Kid","parentFolderId":"inbox1","totalItemCount":3,"unreadItemCount":1,"childFolderCount":0}]}"""),
        )
        val all = client.folders("t")
        assertEquals(3, all.size)
        assertEquals(setOf("inbox1", "arch", "kid"), all.map { it.id }.toSet())
        assertEquals(GraphFolder("kid", "Kid", "inbox1", 3, 1), all.first { it.id == "kid" })
        assertEquals(3, server.requestCount)
        server.takeRequest()
        server.takeRequest()
        assertEquals("/v1.0/me/mailFolders/inbox1/childFolders", server.takeRequest().url.encodedPath)
    }

    @Test
    fun batchMixed() = runBlocking {
        server.enqueue(
            json(
                """{"responses":[
                {"id":"0","status":200,"body":{"parentFolderId":"f9","isRead":true,"flag":{"flagStatus":"flagged"}}},
                {"id":"1","status":404,"body":{"error":{"code":"ErrorItemNotFound"}}},
                {"id":"2","status":429,"headers":{"Retry-After":"7"},"body":{}}]}""",
            ),
        )
        val busy = assertThrows(GraphBusyException::class.java) {
            runBlocking { client.places("t", listOf("a", "b", "c")) }
        }
        assertEquals(7L, busy.retryAfterSeconds)
        server.enqueue(
            json(
                """{"responses":[
                {"id":"0","status":200,"body":{"parentFolderId":"f9","isRead":true,"flag":{"flagStatus":"flagged"}}},
                {"id":"1","status":404,"body":{}}]}""",
            ),
        )
        val map = client.places("t", listOf("a", "b"))
        assertEquals(MailPlace("f9", MailFlags(read = true, starred = true)), map["a"])
        assertTrue(map.containsKey("b"))
        assertNull(map["b"])
    }

    @Test
    fun batchesAreCappedAtTwenty() = runBlocking {
        fun answer(n: Int) = json("""{"responses":[${(0 until n).joinToString(",") { """{"id":"$it","status":404,"body":{}}""" }}]}""")
        server.enqueue(answer(20))
        server.enqueue(answer(5))
        val map = client.places("t", (1..25).map { "m$it" })
        assertEquals(25, map.size)
        assertEquals(20, JSONObject(server.takeRequest().body!!.utf8()).getJSONArray("requests").length())
        assertEquals(5, JSONObject(server.takeRequest().body!!.utf8()).getJSONArray("requests").length())
    }

    @Test
    fun statusCodes() = runBlocking {
        fun status(code: Int): Throwable {
            server.enqueue(fail(code))
            return assertThrows(Throwable::class.java) { runBlocking { client.setRead("t", "m1", true) } }
        }
        assertTrue(status(401) is GraphLoginException)
        assertTrue(status(404) is GraphGoneException)
        assertTrue(status(410) is DeltaExpiredException)
        assertTrue(status(429) is GraphBusyException)
        assertTrue(status(503) is GraphBusyException)
        assertTrue(status(403) is GraphRefusedException)
        assertTrue(status(400) is GraphRefusedException)
        assertTrue(status(500) is GraphUnavailableException)
    }

    @Test
    fun theRequestsCarryTheirData() = runBlocking {
        server.enqueue(json("{}"))
        client.setRead("t", "m1", true)
        val read = server.takeRequest()
        assertEquals("PATCH", read.method)
        assertEquals("/v1.0/me/messages/m1", read.url.encodedPath)
        assertTrue(JSONObject(read.body!!.utf8()).getBoolean("isRead"))
        server.enqueue(json("{}"))
        client.setStarred("t", "m1", false)
        assertEquals("notFlagged", JSONObject(server.takeRequest().body!!.utf8()).getJSONObject("flag").getString("flagStatus"))
        server.enqueue(json("""{"id":"m9"}"""))
        assertEquals("m9", client.move("t", "m1", "f2"))
        val move = server.takeRequest()
        assertEquals("/v1.0/me/messages/m1/move", move.url.encodedPath)
        assertEquals("f2", JSONObject(move.body!!.utf8()).getString("destinationId"))
        server.enqueue(fail(204, ""))
        client.delete("t", "m1")
        assertEquals("DELETE", server.takeRequest().method)
        server.enqueue(fail(404))
        assertEquals(emptyMap<String, String>(), client.wellKnown("t", listOf("archive")))
    }

    @Test
    fun brokenItemsAreNoAnswer() = runBlocking {
        fun broken(block: suspend () -> Unit) {
            val e = assertThrows(GraphException::class.java) { runBlocking { block() } }
            assertTrue(e is GraphUnavailableException)
            assertTrue(e.message, !e.message.orEmpty().contains("SECRETSUBJ"))
        }
        server.enqueue(json("""{"value":[{"subject":"SECRETSUBJ"}]}"""))
        broken { client.delta("t", "f1", null, 0) }
        server.enqueue(json("""{"value":[{"displayName":"SECRETSUBJ"}]}"""))
        broken { client.folders("t") }
        server.enqueue(json("""{"responses":[1]}"""))
        broken { client.places("t", listOf("a")) }
        server.enqueue(json("""{"displayName":"SECRETSUBJ"}"""))
        broken { client.move("t", "a", "f") }
        server.enqueue(json("""{"displayName":"SECRETSUBJ"}"""))
        broken { client.wellKnown("t", listOf("inbox")) }
        server.enqueue(json("""{"value":[{"subject":"SECRETSUBJ"}]}"""))
        broken { client.inboxDelta("t", null) }
    }

    @Test
    fun anExpiredStateBeats404() = runBlocking {
        server.enqueue(fail(404, """{"error":{"code":"syncStateNotFound"}}"""))
        assertThrows(DeltaExpiredException::class.java) { runBlocking { client.inboxDelta("t", null) } }
        server.enqueue(fail(404, """{"error":{"code":"syncStateNotFound"}}"""))
        assertThrows(DeltaExpiredException::class.java) { runBlocking { client.delta("t", "f1", null, 0) } }
        Unit
    }

    @Test
    fun modelsDoNotPrintTheirData() {
        val mail = com.prudii.mail.data.NewMail("id9", "<m9>", null, "SECRETSUBJ", "Nora", "nora@example.test", "r", 0, MailFlags(false, false), emptyList(), "BODYTEXT", null)
        val all = listOf(
            GraphFolder("id9", "SECRETSUBJ", null, 1, 1).toString(),
            GraphMail("id9", mail).toString(),
            MailPlace("id9", MailFlags(false, false)).toString(),
            MailPage(listOf(GraphMail("id9", mail)), listOf("id9"), "https://x.test/SECRETSUBJ", "https://x.test/SECRETSUBJ").toString(),
        ).joinToString()
        assertTrue(all, !all.contains("SECRETSUBJ") && !all.contains("id9") && !all.contains("nora") && !all.contains("BODYTEXT"))
    }

    @Test
    fun aDraftIsMadeFromBase64Mime() = runBlocking {
        val file = java.io.File.createTempFile("mime", ".eml")
        try {
            file.writeBytes(ByteArray(1000) { it.toByte() })
            server.enqueue(MockResponse.Builder().code(201).body("""{"id":"D1"}""").build())
            assertEquals("D1", client.createDraft("t", file))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1.0/me/messages", request.url.encodedPath)
            assertEquals("text/plain", request.headers["Content-Type"]?.substringBefore(';'))
            assertEquals("IdType=\"ImmutableId\"", request.headers["Prefer"])
            assertEquals(1000, java.util.Base64.getMimeDecoder().decode(request.body!!.utf8()).size)
        } finally {
            file.delete()
        }
    }

    @Test
    fun sendDraftIsAskedOnlyOnceAndAnswersAreStatuses() = runBlocking {
        server.enqueue(MockResponse.Builder().code(202).build())
        client.sendDraft("t", "D1")
        assertEquals("/v1.0/me/messages/D1/send", server.takeRequest().url.encodedPath)
        for (code in listOf(200, 400, 404, 429, 503)) {
            server.enqueue(fail(code, "{}", "Retry-After" to "9"))
            val e = assertThrows(GraphStatusException::class.java) { runBlocking { client.sendDraft("t", "D1") } }
            assertEquals(code, e.code)
            assertEquals(9L, e.retryAfterSeconds)
        }
        server.enqueue(fail(401))
        assertThrows(GraphLoginException::class.java) { runBlocking { client.sendDraft("t", "D1") } }
        // A cut connection is not tried again, though OkHttp does so for other requests.
        val before = server.requestCount
        server.enqueue(MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(202).build())
        assertThrows(GraphUnavailableException::class.java) { runBlocking { client.sendDraft("t", "D1") } }
        assertEquals(before + 1, server.requestCount)
    }

    @Test
    fun draftsAreLookedUp() = runBlocking {
        server.enqueue(json("""{"isDraft":true,"parentFolderId":"F1"}"""))
        assertEquals(DraftState(true, "F1"), client.draftState("t", "D1"))
        server.enqueue(fail(404))
        assertNull(client.draftState("t", "D1"))
        server.enqueue(json("""{"value":[{"id":"A","isDraft":true,"parentFolderId":"F1"},{"id":"B","isDraft":false,"parentFolderId":"F2"}]}"""))
        assertEquals(listOf("A" to DraftState(true, "F1"), "B" to DraftState(false, "F2")), client.idsByMessageId("t", "<it's@example.test>"))
        server.takeRequest(); server.takeRequest()
        assertEquals("internetMessageId eq '<it''s@example.test>'", server.takeRequest().url.queryParameter("\$filter"))
        server.enqueue(
            json("""{"value":[{"id":"A","internetMessageHeaders":[{"name":"X-Own","value":"v1"}]},{"id":"B","internetMessageHeaders":[{"name":"X-Own","value":"v2"}]}]}"""),
        )
        assertEquals(listOf("B"), client.idsByOwnHeader("t", "v2"))
        assertEquals("50", server.takeRequest().url.queryParameter("\$top"))
    }

    @Test
    fun sendDraftIsNotFollowedUp() = runBlocking {
        // OkHttp asks 503 with Retry-After 0 and 408 again by itself; a redirect is never followed.
        val answers = listOf(
            fail(503, "{}", "Retry-After" to "0"),
            fail(408),
            fail(307, "{}", "Location" to server.url("/other").toString()),
            fail(308, "{}", "Location" to server.url("/other").toString()),
        )
        for (answer in answers) {
            val before = server.requestCount
            server.enqueue(answer)
            // A second request would find this and succeed.
            server.enqueue(MockResponse.Builder().code(202).build())
            try {
                client.sendDraft("t", "D1")
                org.junit.Assert.fail("must not succeed")
            } catch (_: GraphException) {
            }
            assertEquals(before + 1, server.requestCount)
            server.takeRequest()
            // empty the trap
            client.sendDraft("t", "D1")
            server.takeRequest()
        }
    }

    @Test
    fun aDraftStateNeedsItsField() = runBlocking {
        server.enqueue(json("""{"parentFolderId":"F1"}"""))
        assertThrows(GraphUnavailableException::class.java) { runBlocking { client.draftState("t", "D1") } }
        server.enqueue(json("""{"isDraft":null,"parentFolderId":"F1"}"""))
        assertThrows(GraphUnavailableException::class.java) { runBlocking { client.draftState("t", "D1") } }
        server.enqueue(json("""{"value":[{"id":"A","parentFolderId":"F1"}]}"""))
        assertThrows(GraphUnavailableException::class.java) { runBlocking { client.idsByMessageId("t", "<a@example.test>") } }
        Unit
    }
}
