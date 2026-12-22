package com.prudii.mail.mail.graph

import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import org.junit.After
import org.junit.Assert.assertEquals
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
}
