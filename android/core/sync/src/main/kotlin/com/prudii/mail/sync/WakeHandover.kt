package com.prudii.mail.sync

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the device awake between the end of the alarm broadcast and the start of the
 * service. Every alarm has its own lock, so overlapping starts cannot release each other's.
 */
internal object WakeHandover {
    private const val EXTRA_ID = "wakeHandover"
    private const val TIMEOUT_MILLIS = 30_000L

    private val nextId = AtomicInteger(1)
    private val locks = ConcurrentHashMap<Int, PowerManager.WakeLock>()

    /** Acquires a lock and notes it in [intent]. */
    fun hold(context: Context, intent: Intent) {
        val lock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prudii:sync-handover")
        lock.setReferenceCounted(false)
        lock.acquire(TIMEOUT_MILLIS)
        val id = nextId.getAndIncrement()
        locks[id] = lock
        intent.putExtra(EXTRA_ID, id)
    }

    fun release(intent: Intent?) {
        locks.remove(intent?.getIntExtra(EXTRA_ID, 0) ?: return)?.release()
    }
}
