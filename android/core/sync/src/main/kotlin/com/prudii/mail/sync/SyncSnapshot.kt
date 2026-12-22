package com.prudii.mail.sync

import android.content.Context
import android.os.PowerManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore

internal data class DueAccount(val id: String, val kind: AccountKind, val plannedAt: Long?)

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
) {
    fun due(toleranceMillis: Long): List<DueAccount> {
        val ids = dueAccounts(accounts.filter { it.id !in onHold }, device, toleranceMillis)
        return accounts.filter { it.id in ids }
            .map { DueAccount(it.id, it.kind, plannedRunAt(it, device)) }
    }

    /** Leaves out accounts on hold, also those asked for by id. */
    fun select(request: SyncRequest, toleranceMillis: Long): List<DueAccount> {
        val due = if (request.due) due(toleranceMillis) else emptyList()
        val rest = request.ids - due.map { it.id }.toSet() - onHold
        return due + accounts.filter { it.id in rest }.map { DueAccount(it.id, it.kind, plannedAt = null) }
    }

    /**
     * Accounts in [ranAt] are planned as if they had run at that time. Accounts on hold count
     * as run now, otherwise they would be overdue and set off an alarm every second.
     */
    fun plan(ranAt: Map<String, Long> = emptyMap()): SyncPlan = planSync(
        accounts.map { account ->
            val lastRunAt = if (account.id in onHold) device.now else ranAt[account.id]
            if (lastRunAt == null) account else account.copy(lastRunAt = lastRunAt)
        },
        device,
    )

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
        return SyncSnapshot(active, onHold, device)
    }

    /** See [SyncCore.pausedSince]. */
    suspend fun pausedSince(ignoreBefore: Long): Long? {
        val device = deviceState()
        return activeAccounts().mapNotNull { account ->
            val lastRunAt = account.lastRunAt ?: return@mapNotNull null
            val interval = intervalMinutes(account, device) ?: return@mapNotNull null
            val gapStart = maxOf(lastRunAt, ignoreBefore, pauses.heldUntil(account.id))
            gapStart.takeIf { wasPaused(it, device.now, interval) }
        }.maxOrNull()
    }

    fun deviceState() = DeviceState(
        now = clock(),
        unrestricted = powerManager.isIgnoringBatteryOptimizations(packageName),
        keepAlive = settings.keepAlive,
    )

    private suspend fun activeAccounts() = accounts.schedules().filterNot { pauses.needsLogin(it.id) }
}
