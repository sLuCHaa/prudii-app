package com.prudii.mail.data

/** Must be safe for concurrent use: accounts are synced in parallel. */
interface AccountStore {
    suspend fun schedules(): List<AccountSchedule>

    /** [at] is epoch millis. */
    suspend fun markRun(id: String, at: Long)

    suspend fun setIdle(id: String, idle: IdleSupport)
}
