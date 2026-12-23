package com.prudii.mail.sync

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/** Released early when the work ends; only a safety net otherwise. */
private const val WAKE_LIMIT_MILLIS = RUN_LIMIT_MILLIS + 10_000L

/** Fetches the due accounts once and stops. Started by [SyncAlarmReceiver]. */
class SyncBurstService : Service() {
    private val job = SupervisorJob()
    private val lock = Any()

    // Both guarded by lock.
    private var activeRuns = 0
    private var latestStartId = 0

    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prudii:sync")
        wakeLock.setReferenceCounted(false)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val core = syncCore
        val inForeground = enterForeground(BURST_NOTIFICATION_ID, burstNotification(), ForegroundType.SHORT)
        synchronized(lock) {
            latestStartId = startId
            activeRuns++
            wakeLock.acquire(WAKE_LIMIT_MILLIS)
        }
        WakeHandover.release(intent)
        when {
            core == null -> runEnded()
            !inForeground -> {
                core.scope.launch { core.logRefusedStart(SyncTrigger.ALARM) }
                runEnded()
            }
            else -> launchRun(core)
        }
        return START_NOT_STICKY
    }

    private fun launchRun(core: SyncCore) {
        val scope = CoroutineScope(job + core.dispatcher)
        scope.launch {
            try {
                // The wait for a run in progress does not shorten the time of this one.
                val turn = Job()
                scope.runLimited(turn) { core.runner.runDue(SyncTrigger.ALARM, turn) }
            } finally {
                runEnded()
            }
        }
    }

    /** A start delivered later keeps the service alive, because stopSelf then gets an old id. */
    private fun runEnded() = synchronized(lock) {
        if (--activeRuns == 0) {
            if (wakeLock.isHeld) wakeLock.release()
            stopSelf(latestStartId)
        }
    }

    /** Android's own limit for short services (API 34 on), about 3 minutes. */
    override fun onTimeout(startId: Int) {
        job.cancelChildren(RunTimeLimit())
        stopSelf()
    }

    override fun onDestroy() {
        job.cancel()
        synchronized(lock) { if (wakeLock.isHeld) wakeLock.release() }
        super.onDestroy()
    }
}
