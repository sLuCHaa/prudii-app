package com.prudii.mail.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
}
