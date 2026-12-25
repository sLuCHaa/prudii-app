package com.prudii.mail.data

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

/**
 * Work that nobody waits for (a picture that loads by itself). It lets anything else that wants the account go first:
 * [AccountLocks.withAccount] starts it only when the account is free and no other job waits for it. [low] goes false when somebody
 * does wait for it after all.
 */
class BackgroundWork(@Volatile var low: Boolean = true) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BackgroundWork>
}

/** One job per account at a time: fetching or sending actions. */
class AccountLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val waiting = ConcurrentHashMap<String, AtomicInteger>()

    suspend fun <T> withAccount(accountId: String, work: suspend () -> T): T {
        val background = coroutineContext[BackgroundWork]
        val mutex = locks.getOrPut(accountId) { Mutex() }
        val line = waiting.getOrPut(accountId) { AtomicInteger() }
        // Background work never stands in the line: it takes the lock when it is free and nobody else is waiting for it.
        while (background?.low == true) {
            if (line.get() == 0 && mutex.tryLock()) return try { work() } finally { mutex.unlock() }
            delay(POLL_MS)
        }
        line.incrementAndGet()
        try {
            mutex.lock()
        } finally {
            line.decrementAndGet()
        }
        return try { work() } finally { mutex.unlock() }
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
