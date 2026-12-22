package com.prudii.mail.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One job per account at a time: fetching or sending actions. */
class AccountLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withAccount(accountId: String, work: suspend () -> T): T =
        locks.getOrPut(accountId) { Mutex() }.withLock { work() }
}
