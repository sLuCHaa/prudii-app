package com.prudii.mail.sync

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val WATCHDOG_WORK = "sync-watchdog"

private const val PROVISIONAL_DELAY_MILLIS = 5 * 60_000L

/** The scheduler lock is held meanwhile, so a hanging WorkManager must not block it for good. */
private const val WORK_QUERY_SECONDS = 5L

/** Starts, updates or stops the long-running service to match [SyncPlan.runService]. */
fun interface InstantServiceControl {
    fun update(plan: SyncPlan)
}

/** Keeps exactly one alarm and one periodic job in line with the plan. */
class SyncScheduler internal constructor(
    private val context: Context,
    private val snapshots: SyncSnapshotReader,
    private val instantService: InstantServiceControl,
    private val clock: () -> Long,
) {
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val lock = Mutex()

    /**
     * Arms the alarm without reading the store, so that the chain survives a store that fails
     * or hangs. The next plan replaces or cancels it.
     */
    internal fun armProvisionalAlarm() = applyAlarm(clock() + PROVISIONAL_DELAY_MILLIS)

    /** Call this after every change to accounts, credentials, settings or battery access. */
    suspend fun reschedule() = lock.withLock { apply(snapshots.read().plan()) }

    /** Arms the alarm as if all accounts of [request] ran now, and returns those accounts. */
    internal suspend fun rescheduleBeforeSync(
        toleranceMillis: Long,
        request: SyncRequest = SyncRequest(due = true),
    ): List<DueAccount> = lock.withLock {
        val snapshot = snapshots.read()
        val selected = snapshot.select(request, toleranceMillis)
        apply(snapshot.planWhileRunning(selected))
        selected
    }

    /** [ranAt] keeps an account from being overdue even if the store lost its run. */
    internal suspend fun rescheduleAfterSync(ranAt: Map<String, Long>) =
        lock.withLock { apply(snapshots.read().plan(ranAt)) }

    /** May be repeated with the same plan. Blocks briefly; keep it off the main thread. */
    fun apply(plan: SyncPlan) {
        // The alarm first: nothing that fails later may break the chain.
        applyAlarm(plan.nextAlarmAt)
        try {
            applyWatchdog(plan.workerMinutes)
        } catch (e: Exception) {
            Log.w(TAG, "Watchdog not updated: ${e.javaClass.simpleName}")
        }
        try {
            instantService.update(plan)
        } catch (e: Exception) {
            Log.w(TAG, "Instant service not updated: ${e.javaClass.simpleName}")
        }
    }

    // Apps with battery exemption need no exact alarm permission, and only they get a plan with an alarm.
    @SuppressLint("MissingPermission", "ScheduleExactAlarm")
    private fun applyAlarm(at: Long?) {
        val alarm = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, SyncAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (at == null) {
            alarmManager.cancel(alarm)
            return
        }
        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
        } catch (_: SecurityException) {
            // The exemption was withdrawn after the plan was made.
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
        }
    }

    private fun applyWatchdog(minutes: Int?) {
        val workManager = WorkManager.getInstance(context)
        val current = workManager.getWorkInfosForUniqueWork(WATCHDOG_WORK)
            .get(WORK_QUERY_SECONDS, TimeUnit.SECONDS)
            .firstOrNull { !it.state.isFinished }
        if (minutes == null) {
            if (current != null) workManager.cancelUniqueWork(WATCHDOG_WORK)
            return
        }
        // Updating without need could move the period again and again.
        val wanted = TimeUnit.MINUTES.toMillis(minutes.toLong())
        if (current?.periodicityInfo?.repeatIntervalMillis == wanted) return
        workManager.enqueueUniquePeriodicWork(
            WATCHDOG_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<WatchdogWorker>(minutes.toLong(), TimeUnit.MINUTES).build(),
        )
    }
}
