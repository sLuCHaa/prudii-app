package com.prudii.mail.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLocksTest {
    @Test fun sameAccountRunsOneAtATime() = runBlocking {
        val locks = AccountLocks()
        val running = AtomicInteger()
        val most = AtomicInteger()
        List(5) {
            async(kotlinx.coroutines.Dispatchers.Default) {
                locks.withAccount("a") {
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(10)
                    running.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, most.get())
    }

    @Test fun otherAccountsDoNotWait() = runBlocking {
        val locks = AccountLocks()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val first = launch { locks.withAccount("a") { entered.complete(Unit); release.await() } }
        entered.await()
        var ran = false
        locks.withAccount("b") { ran = true }
        assertTrue(ran)
        release.complete(Unit)
        first.join()
    }

    @Test fun lockIsFreedAfterAnError() = runBlocking {
        val locks = AccountLocks()
        try { locks.withAccount("a") { error("boom") } } catch (_: IllegalStateException) { }
        yield()
        assertEquals(7, locks.withAccount("a") { 7 })
    }

    @Test fun backgroundWorkLetsAWaitingJobGoFirst() = runBlocking {
        val locks = AccountLocks()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val first = launch { locks.withAccount("a") { entered.complete(Unit); release.await(); order += "first" } }
        entered.await()
        // The background job asked first, but a job that waits goes before it.
        val quiet = launch(BackgroundWork()) { locks.withAccount("a") { order += "quiet" } }
        delay(120)
        val sync = launch { locks.withAccount("a") { order += "sync" } }
        delay(120)
        release.complete(Unit)
        listOf(first, quiet, sync).forEach { it.join() }
        assertEquals(listOf("first", "sync", "quiet"), order)
    }

    @Test fun backgroundWorkRunsWhenNobodyWaits() = runBlocking {
        val locks = AccountLocks()
        var ran = false
        withContext(BackgroundWork()) { locks.withAccount("a") { ran = true } }
        assertTrue(ran)
        // And the lock is free again after it.
        assertEquals(7, locks.withAccount("a") { 7 })
    }

    @Test fun backgroundWorkThatIsAskedForStopsGivingWay() = runBlocking {
        val locks = AccountLocks()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val holder = launch { locks.withAccount("a") { entered.complete(Unit); release.await() } }
        entered.await()
        val other = launch { locks.withAccount("a") { } }
        delay(60)
        val ask = BackgroundWork()
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val picture = launch(ask) { locks.withAccount("a") { order += "picture" } }
        delay(120)
        ask.low = false
        delay(120)
        release.complete(Unit)
        listOf(holder, other, picture).forEach { it.join() }
        assertEquals(listOf("picture"), order)
    }
}
