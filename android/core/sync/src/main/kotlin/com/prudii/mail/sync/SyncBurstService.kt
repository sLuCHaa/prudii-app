package com.prudii.mail.sync

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Released early when the work ends; only a safety net otherwise. */
private const val WAKE_LIMIT_MILLIS = RUN_LIMIT_MILLIS + 10_000L

/** Time for a cancelled run to write its log entries while the device is still awake. */
private const val CANCEL_GRACE_MILLIS = 2_000L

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
        val inForeground = enterForeground()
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

    /** False if Android refused; the armed alarm and the watchdog take over then. */
    private fun enterForeground(): Boolean = try {
        val notification = burstNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                BURST_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
            )
        } else {
            startForeground(BURST_NOTIFICATION_ID, notification)
        }
        true
    } catch (e: IllegalStateException) { // includes ForegroundServiceStartNotAllowedException
        Log.w(TAG, "Foreground refused: ${e.javaClass.simpleName}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Foreground refused: ${e.javaClass.simpleName}")
        false
    }

    private fun launchRun(core: SyncCore) {
        val scope = CoroutineScope(job + core.dispatcher)
        val run = scope.launch {
            try {
                core.runner.runDue(SyncTrigger.ALARM)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Sync run failed: ${e.javaClass.simpleName}")
            }
        }
        scope.launch {
            // Not a timeout around the run itself: that would wait for a blocked syncer.
            try {
                if (withTimeoutOrNull(RUN_LIMIT_MILLIS) { run.join() } == null) {
                    run.cancel(RunTimeLimit())
                    withTimeoutOrNull(CANCEL_GRACE_MILLIS) { run.join() }
                }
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
