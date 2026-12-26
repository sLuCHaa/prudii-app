package com.prudii.mail.sync

import android.content.Context
import android.os.PowerManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore

internal data class DueAccount(val id: String, val kind: AccountKind, val plannedAt: Long?, val wifiOnly: Boolean = false)

/** What to fetch: the accounts in [ids], due or not, and with [due] all that are due. */
internal data class SyncRequest(val ids: Set<String> = emptySet(), val due: Boolean = false) {
    val isEmpty get() = ids.isEmpty() && !due

    operator fun plus(other: SyncRequest) = SyncRequest(ids + other.ids, due || other.due)
}

/** Accounts without the login-paused ones, plus the device state, read at one moment. */
internal class SyncSnapshot(
    private val accounts: List<AccountSchedule>,
    private val onHold: Set<String>,
    private val device: DeviceState,
    /** The end of the break of each account on hold. */
    private val holdEnds: Map<String, Long> = emptyMap(),
    /** Accounts with a fetch dropped during a break. */
    missed: Set<String> = emptySet(),
    private val onMissed: (String) -> Unit = {},
) {
    private val missed = missed.toMutableSet()

    fun due(toleranceMillis: Long): List<DueAccount> {
        val ids = dueAccounts(accounts.filter { it.id !in onHold }, device, toleranceMillis) +
            accounts.filter { it.id in missed && it.id !in onHold }.map { it.id }
        return accounts.filter { it.id in ids }
            .map { DueAccount(it.id, it.kind, plannedRunAt(it, device), it.wifiOnly) }
    }

    /** Leaves out accounts on hold, also those asked for by id; those are noted, to be fetched after the break. */
    fun select(request: SyncRequest, toleranceMillis: Long): List<DueAccount> {
        val due = if (request.due) due(toleranceMillis) else emptyList()
        for (id in request.ids) {
            if (id in onHold && accounts.any { it.id == id } && missed.add(id)) onMissed(id)
        }
        val rest = request.ids - due.map { it.id }.toSet() - onHold
        return due + accounts.filter { it.id in rest }.map { DueAccount(it.id, it.kind, plannedAt = null, wifiOnly = it.wifiOnly) }
    }

    /**
     * Accounts in [ranAt] are planned as if they had run at that time. Accounts on hold count
     * as run now, otherwise they would be overdue and set off an alarm every second.
     */
    fun plan(ranAt: Map<String, Long> = emptyMap()): SyncPlan {
        val plan = planSync(
            accounts.map { account ->
                val lastRunAt = if (account.id in onHold) device.now else ranAt[account.id]
                if (lastRunAt == null) account else account.copy(lastRunAt = lastRunAt)
            },
            device,
        )
        // A fetch dropped in a break gets its own alarm at the end of it; the earlier of the two counts.
        val wakeAt = missed.filter { it in onHold }.mapNotNull { holdEnds[it] }.minOrNull() ?: return plan
        return plan.copy(nextAlarmAt = minOf(plan.nextAlarmAt ?: wakeAt, wakeAt))
    }

    /** The plan for when all of [due] start now. */
    fun planWhileRunning(due: List<DueAccount>): SyncPlan = plan(due.associate { it.id to device.now })
}

internal class SyncSnapshotReader(
    context: Context,
    private val accounts: AccountStore,
    private val pauses: SyncPauseStore,
    private val settings: SyncSettings,
    private val clock: () -> Long,
) {
    private val packageName = context.packageName
    private val powerManager = context.getSystemService(PowerManager::class.java)

    suspend fun read(): SyncSnapshot {
        val active = activeAccounts()
        val device = deviceState()
        val onHold = active.map { it.id }.filter { pauses.isOnHold(it, device.now) }.toSet()
        val holdEnds = onHold.associateWith { pauses.heldUntil(it) }
        val missed = active.map { it.id }.filter { pauses.hasMissed(it) }.toSet()
        return SyncSnapshot(active, onHold, device, holdEnds, missed, onMissed = pauses::missed)
    }

    /** See [SyncCore.pausedSince]. */
    suspend fun pausedSince(ignoreBefore: Long): Long? {
        val device = deviceState()
        return activeAccounts().mapNotNull { account ->
            val lastRunAt = account.lastRunAt ?: return@mapNotNull null
            val interval = intervalMinutes(account, device) ?: return@mapNotNull null
            // Time in power save counts as the user's own choice, not as a pause by the system.
            val gapStart = maxOf(lastRunAt, ignoreBefore, pauses.heldUntil(account.id), pauses.slowUntil())
            gapStart.takeIf { wasPaused(it, device.now, interval) }
        }.maxOrNull()
    }

    fun deviceState(): DeviceState {
        val now = clock()
        val powerSave = settings.slowerInPowerSave && powerManager.isPowerSaveMode
        // Remembered so that the slow time is not taken for a pause once the mode ends.
        if (powerSave) pauses.slowUntil(now)
        return DeviceState(
            now = now,
            unrestricted = powerManager.isIgnoringBatteryOptimizations(packageName),
            keepAlive = settings.keepAlive,
            extraMinutes = settings.extraMinutes,
            powerSave = powerSave,
        )
    }

    private suspend fun activeAccounts() = accounts.schedules().filterNot { pauses.needsLogin(it.id) }
}
