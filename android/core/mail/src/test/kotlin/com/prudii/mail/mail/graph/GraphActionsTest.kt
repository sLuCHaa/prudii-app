package com.prudii.mail.mail.graph

import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteMailRef
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NOW = 1_800_000_000_000L

private class ActionTokens : TokenProvider {
    var result: TokenResult = TokenResult.Ok("token")
    override suspend fun token(accountId: String, use: TokenUse) = result
    override suspend fun refused(accountId: String, use: TokenUse) {}
}

@RunWith(RobolectricTestRunner::class)
class GraphActionsTest {
    private val server = MockWebServer().apply { start() }
    private val wire = OkHttpGraphClient({ NOW }, server.url("/").toString().trimEnd('/')) {}
    private val box = FakeGraphMailbox()
    private val tokens = ActionTokens()
    private val troubles = mutableListOf<ConnectionTrouble>()
    private val onWire = GraphActions(GraphCalls(tokens, wire), { NOW }, { troubles += it })
    private val onFake = GraphActions(GraphCalls(tokens, box), { NOW }, { troubles += it })

    @After fun stop() { server.close() }

    private fun ref(id: String, folder: String = "INBOX", attempts: Int = 0) = RemoteMailRef(folder, id, "<$id@example.test>", attempts)

    private fun reply(code: Int, body: String = "{}", vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build()

    @Test fun readAndStar() = runBlocking {
        server.enqueue(reply(200))
        server.enqueue(reply(200))
        server.enqueue(reply(200))
        assertEquals(ActionResult.Done, onWire.markRead("a", ref("m1"), true))
        assertEquals(ActionResult.Done, onWire.star("a", ref("m1"), true))
        assertEquals(ActionResult.Done, onWire.star("a", ref("m1"), false))
        val read = server.takeRequest()
        assertEquals("PATCH", read.method)
        assertEquals(setOf("isRead"), JSONObject(read.body!!.utf8()).keys().asSequence().toSet())
        assertTrue(JSONObject(read.body!!.utf8()).getBoolean("isRead"))
        val on = JSONObject(server.takeRequest().body!!.utf8())
        assertEquals(setOf("flag"), on.keys().asSequence().toSet())
        assertEquals(setOf("flagStatus"), on.getJSONObject("flag").keys().asSequence().toSet())
        assertEquals("flagged", on.getJSONObject("flag").getString("flagStatus"))
        assertEquals("notFlagged", JSONObject(server.takeRequest().body!!.utf8()).getJSONObject("flag").getString("flagStatus"))
    }

    @Test fun moveReturnsId() = runBlocking {
        server.enqueue(reply(201, """{"id":"new-id"}"""))
        assertEquals(ActionResult.Moved("new-id"), onWire.move("a", ref("m1"), "ARCHIVE"))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("ARCHIVE", JSONObject(request.body!!.utf8()).getString("destinationId"))
    }

    @Test fun moveAfterLostAnswer() = runBlocking {
        box.folder("INBOX"); box.folder("ARCHIVE")
        val arrived = box.add("ARCHIVE", 1)
        assertEquals(ActionResult.Moved(arrived), onFake.move("a", ref(arrived, attempts = 1), "ARCHIVE"))
        assertTrue(box.changes.isEmpty())
        // Still in the source: exactly one move.
        val waiting = box.add("INBOX", 2)
        assertEquals(ActionResult.Moved(waiting), onFake.move("a", ref(waiting, attempts = 1), "ARCHIVE"))
        assertEquals(listOf("move"), box.changes)
        assertEquals("ARCHIVE", box.msgs.getValue(waiting).folder)
    }

    @Test fun moveToTheFolderTheRowSaysAlreadyIsOnlyLookedUp() = runBlocking {
        box.folder("INBOX"); box.folder("ARCHIVE")
        val mail = box.add("ARCHIVE", 1)
        // The row says archive; no earlier try: the server is asked where the mail is, no move into the same folder.
        assertEquals(ActionResult.Moved(mail), onFake.move("a", ref(mail, folder = "ARCHIVE"), "ARCHIVE"))
        assertTrue(box.changes.isEmpty())
    }

    @Test fun aBigAnswerToAChangeIsStillASuccess() = runBlocking {
        val big = "x".repeat(2 shl 20)
        server.enqueue(reply(200, """{"pad":"$big"}"""))
        server.enqueue(reply(200, """{"pad":"$big"}"""))
        server.enqueue(reply(200, """{"pad":"$big"}"""))
        assertEquals(ActionResult.Done, onWire.markRead("a", ref("m1"), true))
        assertEquals(ActionResult.Done, onWire.star("a", ref("m1"), true))
        assertEquals(ActionResult.Done, onWire.delete("a", ref("m1")))
        val prefer = server.takeRequest().headers.values("Prefer").joinToString(",")
        assertTrue(prefer, prefer.contains("IdType=\"ImmutableId\"") && prefer.contains("return=minimal"))
    }

    @Test fun movedOnPcMeanwhile() = runBlocking {
        box.folder("INBOX"); box.folder("ARCHIVE"); box.folder("OTHER")
        val mail = box.add("OTHER", 1)
        assertEquals(ActionResult.Moved(mail), onFake.move("a", ref(mail, attempts = 1), "ARCHIVE"))
        assertEquals("ARCHIVE", box.msgs.getValue(mail).folder)
        // Gone from the server: nothing to move.
        assertEquals(ActionResult.Gone, onFake.move("a", ref("nothing", attempts = 1), "ARCHIVE"))
    }

    @Test fun deleteTwice() = runBlocking {
        server.enqueue(MockResponse.Builder().code(204).build())
        server.enqueue(reply(404))
        assertEquals(ActionResult.Done, onWire.delete("a", ref("m1")))
        assertEquals(ActionResult.Gone, onWire.delete("a", ref("m1")))
    }

    @Test fun emptyTrashDeletesInBatchesUntilTheFolderIsEmpty() = runBlocking {
        server.enqueue(reply(200, """{"value":[{"id":"x1"},{"id":"x2"}]}"""))
        server.enqueue(reply(200, """{"responses":[{"id":"0","status":204},{"id":"1","status":404}]}"""))
        server.enqueue(reply(200, """{"value":[]}"""))
        assertEquals(ActionResult.Done, onWire.emptyTrash("a", "TRASHID"))
        val list = server.takeRequest()
        assertEquals("GET", list.method)
        assertTrue(list.url.encodedPath.endsWith("/me/mailFolders/TRASHID/messages"))
        val batch = server.takeRequest()
        assertEquals("POST", batch.method)
        val requests = JSONObject(batch.body!!.utf8()).getJSONArray("requests")
        assertEquals(2, requests.length())
        for (i in 0 until requests.length()) {
            assertEquals("DELETE", requests.getJSONObject(i).getString("method"))
            assertTrue(requests.getJSONObject(i).getString("url").startsWith("/me/messages/x"))
        }
        assertEquals("GET", server.takeRequest().method)
        assertEquals(3, server.requestCount)
    }

    @Test fun emptyTrashAnswersLikeEveryOtherAction() = runBlocking {
        server.enqueue(reply(200, """{"value":[{"id":"x1"}]}"""))
        server.enqueue(reply(200, """{"responses":[{"id":"0","status":403}]}"""))
        assertEquals(ActionResult.Refused, onWire.emptyTrash("a", "TRASHID"))
        server.enqueue(reply(401))
        server.enqueue(reply(401))
        assertEquals(ActionResult.NeedsLogin, onWire.emptyTrash("a", "TRASHID"))
    }

    @Test fun emptyTrashTouchesOnlyTheFolderAsked() = runBlocking {
        box.folder("INBOX")
        box.folder("TRASH")
        val kept = box.add("INBOX", 1)
        val a = box.add("TRASH", 2)
        val b = box.add("TRASH", 3)
        assertEquals(ActionResult.Done, onFake.emptyTrash("a", "TRASH"))
        assertEquals(setOf(kept), box.msgs.keys)
        assertTrue(a !in box.msgs && b !in box.msgs)
    }

    @Test fun answers() = runBlocking {
        server.enqueue(reply(429, "{}", "Retry-After" to "30"))
        assertEquals(ActionResult.Pause(NOW + 30_000), onWire.markRead("a", ref("m1"), true))
        server.enqueue(reply(429))
        assertEquals(ActionResult.Pause(NOW + 60_000), onWire.markRead("a", ref("m1"), true))
        server.enqueue(reply(401))
        server.enqueue(reply(401))
        assertEquals(ActionResult.NeedsLogin, onWire.markRead("a", ref("m1"), true))
        server.enqueue(reply(403))
        assertEquals(ActionResult.Refused, onWire.markRead("a", ref("m1"), true))
        assertTrue(troubles.isEmpty())
        server.enqueue(reply(500))
        assertEquals(ActionResult.RetryLater, onWire.markRead("a", ref("m1"), true))
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
        server.close()
        assertEquals(ActionResult.RetryLater, onWire.markRead("a", ref("m1"), true))
        assertEquals(ConnectionTrouble.UNREACHABLE, troubles.last())
        tokens.result = TokenResult.NeedsLogin
        assertEquals(ActionResult.NeedsLogin, onFake.markRead("a", ref("m1"), true))
    }
}
