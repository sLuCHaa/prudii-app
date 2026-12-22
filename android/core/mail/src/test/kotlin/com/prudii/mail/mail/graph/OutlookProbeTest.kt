package com.prudii.mail.mail.graph

import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.net.ConnectionTrouble
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutlookProbeTest {
    private class Store : GraphStateStore {
        val map = mutableMapOf<String, String>()
        override fun load(accountId: String) = map[accountId]
        override fun save(accountId: String, deltaLink: String) { map[accountId] = deltaLink }
        override fun forget(accountId: String) { map.remove(accountId) }
    }

    private class Tokens : TokenProvider {
        var result: TokenResult = TokenResult.Ok("t1")
        val refused = mutableListOf<Pair<String, TokenUse>>()
        var n = 1
        override suspend fun token(accountId: String, use: TokenUse) =
            if (result is TokenResult.Ok) TokenResult.Ok("t${n}") else result
        override suspend fun refused(accountId: String, use: TokenUse) { refused += accountId to use; n++ }
    }

    private class Graph(var script: (String, String?) -> DeltaPage) : GraphClient {
        val calls = mutableListOf<Pair<String, String?>>()
        override suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage {
            calls += token to deltaLink
            return script(token, deltaLink)
        }
    }

    private val store = Store()
    private val tokens = Tokens()
    private val troubles = mutableListOf<ConnectionTrouble>()
    private val now = 1_000_000L
    private fun probe(graph: Graph) = OutlookProbe(tokens, graph, store, { now }, { troubles += it })

    private fun page(vararg ids: String, next: String? = null, delta: String? = null) =
        DeltaPage(ids.toList(), emptyList(), next, delta)

    @Test
    fun theFirstRunFollowsAllPagesAndStoresTheLink() = runTest {
        val graph = Graph { _, link ->
            when (link) {
                null -> page("a", next = "n1")
                "n1" -> page("b", delta = "d1")
                else -> error("unexpected")
            }
        }
        assertEquals(SyncResult.Ok(0), probe(graph).sync("x"))
        assertEquals("d1", store.load("x"))
    }

    @Test
    fun theSecondRunCountsDistinctIds() = runTest {
        store.save("x", "d1")
        val graph = Graph { _, link ->
            if (link == "d1") page("a", "b", next = "n") else page("b", "c", delta = "d2")
        }
        assertEquals(SyncResult.Ok(3), probe(graph).sync("x"))
        assertEquals("d2", store.load("x"))
    }

    @Test
    fun theLinkIsStoredOnlyAfterTheLastPage() = runTest {
        store.save("x", "d1")
        val graph = Graph { _, link -> if (link == "d1") page("a", next = "n") else throw GraphUnavailableException(ConnectionTrouble.SERVER) }
        assertEquals(SyncResult.Failed, probe(graph).sync("x"))
        assertEquals("d1", store.load("x"))
        assertEquals(listOf(ConnectionTrouble.SERVER), troubles)
    }

    @Test
    fun anExpiredLinkStartsOver() = runTest {
        store.save("x", "old")
        val graph = Graph { _, link -> if (link == "old") throw DeltaExpiredException() else page("a", delta = "new") }
        assertEquals(SyncResult.Ok(0), probe(graph).sync("x"))
        assertEquals("new", store.load("x"))
    }

    @Test
    fun anExpiredLinkTwiceIsNoLoop() = runTest {
        store.save("x", "old")
        val graph = Graph { _, _ -> throw DeltaExpiredException() }
        assertEquals(SyncResult.Failed, probe(graph).sync("x"))
        assertEquals(2, graph.calls.size)
        assertNull(store.load("x"))
    }

    @Test
    fun aRefusedTokenIsRenewedOnce() = runTest {
        var first = true
        val graph = Graph { _, _ -> if (first) { first = false; throw GraphLoginException() } else page(delta = "d") }
        assertEquals(SyncResult.Ok(0), probe(graph).sync("x"))
        assertEquals(listOf("x" to TokenUse.GRAPH), tokens.refused)
        assertEquals(listOf("t1", "t2"), graph.calls.map { it.first })
        assertEquals(graph.calls[0].second, graph.calls[1].second)
    }

    @Test
    fun twoRefusalsNeedALogin() = runTest {
        val graph = Graph { _, _ -> throw GraphLoginException() }
        assertEquals(SyncResult.NeedsLogin, probe(graph).sync("x"))
        assertEquals(2, graph.calls.size)
    }

    @Test
    fun tokenProblemsNeverReachGraph() = runTest {
        val graph = Graph { _, _ -> error("no call") }
        tokens.result = TokenResult.NeedsLogin
        assertEquals(SyncResult.NeedsLogin, probe(graph).sync("x"))
        tokens.result = TokenResult.Offline
        assertEquals(SyncResult.Failed, probe(graph).sync("x"))
        assertEquals(listOf(ConnectionTrouble.UNREACHABLE), troubles)
        assertEquals(0, graph.calls.size)
    }

    @Test
    fun busyAnswersSetTheNextTry() = runTest {
        var seconds: Long? = 120
        val graph = Graph { _, _ -> throw GraphBusyException(seconds) }
        assertEquals(SyncResult.RetryLater(now + 120_000), probe(graph).sync("x"))
        seconds = null
        assertEquals(SyncResult.RetryLater(now + 60_000), probe(graph).sync("x"))
        seconds = 999_999
        assertEquals(SyncResult.RetryLater(now + 3_600_000), probe(graph).sync("x"))
    }
}
