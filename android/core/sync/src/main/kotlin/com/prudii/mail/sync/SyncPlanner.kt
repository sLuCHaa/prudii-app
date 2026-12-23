package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode

enum class SlowReason { NEEDS_BATTERY_ACCESS, NO_IDLE, POP3_HAS_NO_INSTANT }

/** [now] is epoch millis; [unrestricted] means exempt from battery optimisation. */
data class DeviceState(val now: Long, val unrestricted: Boolean, val keepAlive: Boolean)

data class SyncPlan(
    val idleAccounts: Set<String>,
    val runService: Boolean,
    /** Epoch millis; set even while the service runs. */
    val nextAlarmAt: Long?,
    /** 15, 30, 60 or null. */
    val workerMinutes: Int?,
    /** Accounts running slower than chosen. */
    val slower: Map<String, SlowReason>,
)

private const val MINUTE_MILLIS = 60_000L

/** Shortest interval that works with WorkManager alone, without alarms. */
private const val WORKER_MIN_MINUTES = 15
private const val FALLBACK_POLL_MINUTES = 5
private const val OUTLOOK_POLL_MINUTES = 2
private const val OVERDUE_DELAY_MILLIS = 1_000L
internal const val DUE_TOLERANCE_MILLIS = 30_000L

/**
 * The speed an account really runs at. An [idle] account is additionally fetched
 * every [minutes] by the worker.
 */
private data class Pace(
    val minutes: Int,
    val idle: Boolean = false,
    val reason: SlowReason? = null,
) {
    val intervalMillis get() = minutes * MINUTE_MILLIS
    val needsAlarm get() = !idle && minutes < WORKER_MIN_MINUTES
}

/** Null for accounts that are only fetched by hand. */
private fun effectivePace(account: AccountSchedule, unrestricted: Boolean): Pace? {
    val possible = when (account.mode) {
        SyncMode.INSTANT -> when {
            account.kind == AccountKind.POP3 ->
                Pace(FALLBACK_POLL_MINUTES, reason = SlowReason.POP3_HAS_NO_INSTANT)
            account.idle != IdleSupport.NO -> Pace(WORKER_MIN_MINUTES, idle = true)
            account.kind == AccountKind.OUTLOOK ->
                Pace(OUTLOOK_POLL_MINUTES, reason = SlowReason.NO_IDLE)
            else -> Pace(FALLBACK_POLL_MINUTES, reason = SlowReason.NO_IDLE)
        }
        SyncMode.EVERY_5 -> Pace(5)
        SyncMode.EVERY_15 -> Pace(15)
        SyncMode.EVERY_30 -> Pace(30)
        SyncMode.EVERY_60 -> Pace(60)
        SyncMode.MANUAL -> return null
    }
    // Both IDLE and short intervals need the battery exemption.
    return if (!unrestricted && (possible.idle || possible.needsAlarm)) {
        Pace(WORKER_MIN_MINUTES, reason = SlowReason.NEEDS_BATTERY_ACCESS)
    } else {
        possible
    }
}

private fun nextRunAt(lastRunAt: Long?, intervalMillis: Long, now: Long): Long = when {
    lastRunAt == null -> now + OVERDUE_DELAY_MILLIS
    lastRunAt > now -> now + intervalMillis // the clock was moved back
    lastRunAt + intervalMillis <= now -> now + OVERDUE_DELAY_MILLIS
    else -> lastRunAt + intervalMillis
}

fun planSync(accounts: List<AccountSchedule>, device: DeviceState): SyncPlan {
    val paced = accounts.mapNotNull { account ->
        effectivePace(account, device.unrestricted)?.let { account to it }
    }
    val idleAccounts = paced.filter { (_, pace) -> pace.idle }.map { (account, _) -> account.id }.toSet()
    val nextAlarmAt = paced
        .filter { (_, pace) -> pace.needsAlarm }
        .minOfOrNull { (account, pace) ->
            nextRunAt(account.lastRunAt, pace.intervalMillis, device.now)
        }
    val runService = idleAccounts.isNotEmpty() ||
        paced.any { (_, pace) -> pace.minutes == OUTLOOK_POLL_MINUTES } ||
        (device.keepAlive && nextAlarmAt != null)
    val workerMinutes = if (idleAccounts.isNotEmpty() || nextAlarmAt != null) {
        WORKER_MIN_MINUTES
    } else {
        paced.minOfOrNull { (_, pace) -> pace.minutes }
    }
    val slower = paced.mapNotNull { (account, pace) -> pace.reason?.let { account.id to it } }.toMap()
    return SyncPlan(idleAccounts, runService, nextAlarmAt, workerMinutes, slower)
}

/**
 * Accounts to fetch now. [toleranceMillis] is how much too early a run may be, capped at a
 * third of the account's interval.
 */
fun dueAccounts(
    accounts: List<AccountSchedule>,
    device: DeviceState,
    toleranceMillis: Long = DUE_TOLERANCE_MILLIS,
): Set<String> =
    accounts.filter { account ->
        val pace = effectivePace(account, device.unrestricted) ?: return@filter false
        val tolerance = minOf(toleranceMillis, pace.intervalMillis / 3)
        val last = account.lastRunAt
        last == null || last > device.now || device.now - last >= pace.intervalMillis - tolerance
    }.map { it.id }.toSet()

/**
 * How often the account is really fetched now; null: at once (IDLE) or by hand. On top of [effectivePace]: the
 * same pace the planner uses, so what the screens say is what happens.
 */
fun currentMinutes(account: AccountSchedule, unrestricted: Boolean): Int? =
    effectivePace(account, unrestricted)?.takeUnless { it.idle }?.minutes

/** How often the account is fetched at the moment; null if only by hand. */
internal fun intervalMinutes(account: AccountSchedule, device: DeviceState): Int? =
    effectivePace(account, device.unrestricted)?.minutes

/** When the account's next run was meant to be; null if it never ran or the clock was moved back. */
internal fun plannedRunAt(account: AccountSchedule, device: DeviceState): Long? {
    val pace = effectivePace(account, device.unrestricted) ?: return null
    val last = account.lastRunAt?.takeIf { it <= device.now } ?: return null
    return last + pace.intervalMillis
}
