package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_000_000_000L
private const val M = 60_000L

class SyncPlannerTest {
    private fun account(
        mode: SyncMode,
        id: String = "a",
        kind: AccountKind = AccountKind.IMAP,
        idle: IdleSupport = IdleSupport.UNKNOWN,
        lastRunAt: Long? = NOW,
    ) = AccountSchedule(id, kind, mode, idle, lastRunAt)

    private val free = DeviceState(NOW, unrestricted = true, keepAlive = false)
    private val restricted = free.copy(unrestricted = false)

    private fun plan(vararg accounts: AccountSchedule, device: DeviceState = free) =
        planSync(accounts.toList(), device)

    private fun due(account: AccountSchedule, device: DeviceState = free) =
        dueAccounts(listOf(account), device)

    @Test
    fun fiveMinutes() {
        val plan = plan(account(SyncMode.EVERY_5, lastRunAt = NOW - 2 * M))
        assertEquals(NOW + 3 * M, plan.nextAlarmAt)
        assertFalse(plan.runService)
        assertEquals(15, plan.workerMinutes)
        assertTrue(plan.slower.isEmpty())
    }

    @Test
    fun fiveMinutesRestricted() {
        val plan = plan(account(SyncMode.EVERY_5), device = restricted)
        assertNull(plan.nextAlarmAt)
        assertEquals(15, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.NEEDS_BATTERY_ACCESS), plan.slower)
    }

    @Test
    fun fiveMinutesKeepAlive() {
        val plan = plan(
            account(SyncMode.EVERY_5, lastRunAt = NOW - 2 * M),
            device = free.copy(keepAlive = true),
        )
        assertTrue(plan.runService)
        assertEquals(NOW + 3 * M, plan.nextAlarmAt)
    }

    @Test
    fun keepAliveRestrictedRunsNoService() {
        val plan = plan(account(SyncMode.EVERY_5), device = restricted.copy(keepAlive = true))
        assertFalse(plan.runService)
        assertNull(plan.nextAlarmAt)
    }

    @Test
    fun instant() {
        for (kind in listOf(AccountKind.IMAP, AccountKind.GMAIL, AccountKind.OUTLOOK)) {
            val plan = plan(account(SyncMode.INSTANT, kind = kind))
            assertEquals(setOf("a"), plan.idleAccounts)
            assertTrue(plan.runService)
            assertNull(plan.nextAlarmAt)
            assertEquals(15, plan.workerMinutes)
            assertTrue(plan.slower.isEmpty())
        }
    }

    @Test
    fun instantRestricted() {
        val plan = plan(account(SyncMode.INSTANT, idle = IdleSupport.YES), device = restricted)
        assertTrue(plan.idleAccounts.isEmpty())
        assertFalse(plan.runService)
        assertNull(plan.nextAlarmAt)
        assertEquals(15, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.NEEDS_BATTERY_ACCESS), plan.slower)
    }

    @Test
    fun instantWithoutIdle() {
        val plan = plan(account(SyncMode.INSTANT, idle = IdleSupport.NO))
        assertEquals(NOW + 5 * M, plan.nextAlarmAt)
        assertEquals(mapOf("a" to SlowReason.NO_IDLE), plan.slower)
        assertFalse(plan.runService)
    }

    @Test
    fun outlookWithoutIdle() {
        val plan = plan(account(SyncMode.INSTANT, kind = AccountKind.OUTLOOK, idle = IdleSupport.NO))
        assertEquals(NOW + 2 * M, plan.nextAlarmAt)
        assertTrue(plan.runService)
        assertEquals(mapOf("a" to SlowReason.NO_IDLE), plan.slower)
    }

    @Test
    fun outlookWithoutIdleRestricted() {
        val plan = plan(
            account(SyncMode.INSTANT, kind = AccountKind.OUTLOOK, idle = IdleSupport.NO),
            device = restricted,
        )
        assertNull(plan.nextAlarmAt)
        assertFalse(plan.runService)
        assertEquals(15, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.NEEDS_BATTERY_ACCESS), plan.slower)
    }

    @Test
    fun pop3Instant() {
        val plan = plan(account(SyncMode.INSTANT, kind = AccountKind.POP3))
        assertTrue(plan.idleAccounts.isEmpty())
        assertEquals(NOW + 5 * M, plan.nextAlarmAt)
        assertEquals(mapOf("a" to SlowReason.POP3_HAS_NO_INSTANT), plan.slower)
    }

    @Test
    fun instantPlusPop3() {
        val plan = plan(
            account(SyncMode.INSTANT),
            account(SyncMode.EVERY_5, id = "b", kind = AccountKind.POP3),
        )
        assertTrue(plan.runService)
        assertEquals(NOW + 5 * M, plan.nextAlarmAt)
    }

    @Test
    fun earliestAlarmWins() {
        val plan = plan(
            account(SyncMode.EVERY_5, lastRunAt = NOW - 1 * M),
            account(SyncMode.EVERY_5, id = "b", lastRunAt = NOW - 4 * M),
        )
        assertEquals(NOW + 1 * M, plan.nextAlarmAt)
    }

    @Test
    fun overdue() {
        val plan = plan(account(SyncMode.EVERY_5, lastRunAt = NOW - 20 * M))
        assertEquals(NOW + 1_000, plan.nextAlarmAt)
    }

    @Test
    fun neverRan() {
        val account = account(SyncMode.EVERY_5, lastRunAt = null)
        assertEquals(NOW + 1_000, plan(account).nextAlarmAt)
        assertEquals(setOf("a"), due(account))
    }

    @Test
    fun clockMovedBack() {
        val account = account(SyncMode.EVERY_5, lastRunAt = NOW + 60 * M)
        assertEquals(NOW + 5 * M, plan(account).nextAlarmAt)
        assertEquals(setOf("a"), due(account))
    }

    @Test
    fun onlyThirty() {
        val plan = plan(account(SyncMode.EVERY_30))
        assertEquals(30, plan.workerMinutes)
        assertNull(plan.nextAlarmAt)
        assertFalse(plan.runService)
    }

    @Test
    fun manualOnly() {
        val account = account(SyncMode.MANUAL, lastRunAt = null)
        val plan = plan(account, device = free.copy(keepAlive = true))
        assertTrue(plan.idleAccounts.isEmpty())
        assertFalse(plan.runService)
        assertNull(plan.nextAlarmAt)
        assertNull(plan.workerMinutes)
        assertTrue(plan.slower.isEmpty())
        assertTrue(due(account).isEmpty())
    }

    @Test
    fun dueWithinThirtySeconds() {
        val boundary = NOW - 5 * M + 30_000
        assertEquals(setOf("a"), due(account(SyncMode.EVERY_5, lastRunAt = boundary)))
        assertTrue(due(account(SyncMode.EVERY_5, lastRunAt = boundary + 1)).isEmpty())
    }

    @Test
    fun idleAccountIsDueEveryFifteenMinutes() {
        assertTrue(due(account(SyncMode.INSTANT, lastRunAt = NOW - 14 * M)).isEmpty())
        assertEquals(setOf("a"), due(account(SyncMode.INSTANT, lastRunAt = NOW - 15 * M)))
    }

    @Test
    fun dueUsesReducedSpeed() {
        val account = account(SyncMode.EVERY_5, lastRunAt = NOW - 5 * M)
        assertEquals(setOf("a"), due(account))
        assertTrue(due(account, restricted).isEmpty())
    }

    @Test
    fun toleranceIsCappedAtAThirdOfTheInterval() {
        fun dueEarly(mode: SyncMode, age: Long) =
            dueAccounts(listOf(account(mode, lastRunAt = NOW - age)), free, 5 * M).isNotEmpty()

        assertTrue(dueEarly(SyncMode.EVERY_15, 10 * M))
        assertFalse(dueEarly(SyncMode.EVERY_15, 10 * M - 1))
        assertTrue(dueEarly(SyncMode.EVERY_60, 55 * M))
        assertFalse(dueEarly(SyncMode.EVERY_60, 55 * M - 1))
        assertTrue(dueEarly(SyncMode.EVERY_5, 200_000))
        assertFalse(dueEarly(SyncMode.EVERY_5, 199_999))
    }

    @Test
    fun currentMinutesAgreesWithThePlanner() {
        val kinds = listOf(AccountKind.IMAP, AccountKind.GMAIL, AccountKind.OUTLOOK, AccountKind.POP3)
        for (kind in kinds) for (mode in SyncMode.entries) for (idle in IdleSupport.entries) for (free in listOf(true, false)) {
            val account = account(mode, kind = kind, idle = idle)
            val device = DeviceState(NOW, unrestricted = free, keepAlive = false)
            val plan = planSync(listOf(account), device)
            val minutes = currentMinutes(account.copy(), device)
            val label = "$kind $mode $idle $free"
            when {
                mode == SyncMode.MANUAL -> assertNull(label, minutes)
                "a" in plan.idleAccounts -> assertNull(label, minutes)
                else -> assertEquals(label, intervalMinutes(account, device), minutes)
            }
            // The reason for a slower pace is given exactly when the real pace differs from the chosen one.
            if (plan.slower.containsKey("a")) assertEquals(label, intervalMinutes(account, device), minutes)
        }
    }

    @Test
    fun currentMinutesOfTheUsualCases() {
        assertEquals(15, currentMinutes(account(SyncMode.INSTANT), restricted))
        assertNull(currentMinutes(account(SyncMode.INSTANT), free))
        assertEquals(5, currentMinutes(account(SyncMode.INSTANT, idle = IdleSupport.NO), free))
        assertEquals(
            2, currentMinutes(account(SyncMode.INSTANT, kind = AccountKind.OUTLOOK, idle = IdleSupport.NO), free),
        )
        assertEquals(5, currentMinutes(account(SyncMode.INSTANT, kind = AccountKind.POP3), free))
        assertEquals(30, currentMinutes(account(SyncMode.EVERY_30), restricted))
        assertNull(currentMinutes(account(SyncMode.MANUAL), free))
    }

    private val extra60 = free.copy(extraMinutes = 60)
    private val saving = free.copy(powerSave = true)

    @Test
    fun onlyInstantAccountsWithSixtyNeedNoAlarmAndAskEverySixtyMinutes() {
        val plan = plan(account(SyncMode.INSTANT), device = extra60)
        assertEquals(60, plan.workerMinutes)
        assertNull(plan.nextAlarmAt)
        assertEquals(setOf("a"), plan.idleAccounts)
    }

    @Test
    fun instantWithSixtyAndAFiveMinuteAccountWorkEveryFifteen() {
        val plan = plan(account(SyncMode.INSTANT), account(SyncMode.EVERY_5, id = "b"), device = extra60)
        assertEquals(15, plan.workerMinutes)
    }

    @Test
    fun instantWithSixtyAndAThirtyMinuteAccountWorkEveryThirty() {
        val plan = plan(account(SyncMode.INSTANT), account(SyncMode.EVERY_30, id = "b"), device = extra60)
        assertEquals(30, plan.workerMinutes)
    }

    @Test
    fun withoutBatteryAccessTheExtraFetchStaysAtFifteen() {
        val plan = plan(account(SyncMode.INSTANT), device = restricted.copy(extraMinutes = 60))
        assertEquals(15, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.NEEDS_BATTERY_ACCESS), plan.slower)
    }

    @Test
    fun theInstantAccountIsDueAfterTheChosenTime() {
        assertFalse(isDue(account(SyncMode.INSTANT, lastRunAt = NOW - 54 * M), extra60))
        assertTrue(isDue(account(SyncMode.INSTANT, lastRunAt = NOW - 60 * M), extra60))
    }

    private fun isDue(account: AccountSchedule, device: DeviceState): Boolean = due(account, device).isNotEmpty()

    @Test
    fun powerSaveMakesFiveMinutesThirty() {
        val plan = plan(account(SyncMode.EVERY_5), device = saving)
        assertNull(plan.nextAlarmAt)
        assertEquals(30, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.POWER_SAVE), plan.slower)
        assertEquals(30, currentMinutes(account(SyncMode.EVERY_5), saving))
    }

    @Test
    fun powerSaveMakesOutlookWithoutIdleThirtyAndNeedsNoService() {
        val outlook = account(SyncMode.INSTANT, kind = AccountKind.OUTLOOK, idle = IdleSupport.NO)
        val plan = plan(outlook, device = saving.copy(keepAlive = true))
        assertEquals(30, plan.workerMinutes)
        assertFalse(plan.runService)
        assertEquals(mapOf("a" to SlowReason.POWER_SAVE), plan.slower)
    }

    @Test
    fun powerSaveLeavesSixtyAlone() {
        val plan = plan(account(SyncMode.EVERY_60), device = saving)
        assertEquals(60, plan.workerMinutes)
        assertTrue(plan.slower.isEmpty())
    }

    @Test
    fun powerSaveDropsPushOfAnInstantAccount() {
        val plan = plan(account(SyncMode.INSTANT), device = saving)
        assertTrue(plan.idleAccounts.isEmpty())
        assertFalse(plan.runService)
        assertEquals(30, plan.workerMinutes)
        assertEquals(mapOf("a" to SlowReason.POWER_SAVE), plan.slower)
        assertEquals(30, currentMinutes(account(SyncMode.INSTANT), saving))
        assertEquals(setOf("a"), plan(account(SyncMode.INSTANT), device = free).idleAccounts)
    }

    @Test
    fun powerSaveOffChangesNothing() {
        val plan = plan(account(SyncMode.EVERY_5), device = free.copy(powerSave = false))
        assertTrue(plan.slower.isEmpty())
        assertEquals(15, plan.workerMinutes)
    }
}
