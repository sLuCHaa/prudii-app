package com.prudii.mail.sync

import com.prudii.mail.data.FetchScope
import org.junit.Assert.assertEquals
import org.junit.Test

class FetchScopesTest {
    private val now = 1_000_000_000_000L
    private val hour = 3_600_000L
    private val background = listOf(SyncTrigger.SERVICE, SyncTrigger.ALARM, SyncTrigger.WATCHDOG)
    private val all = background + listOf(SyncTrigger.OPEN, SyncTrigger.MANUAL)

    @Test
    fun switchedOffIsAlwaysAll() {
        for (t in all) assertEquals(FetchScope.ALL, scopeFor(t, false, 6, now - hour, now))
    }

    @Test
    fun openAndManualGetEverything() {
        for (t in listOf(SyncTrigger.OPEN, SyncTrigger.MANUAL)) assertEquals(FetchScope.ALL, scopeFor(t, true, 6, now - hour, now))
    }

    @Test
    fun backgroundRunsAreCoreWhileTheLastFullRunIsRecent() {
        for (t in background) assertEquals(FetchScope.CORE, scopeFor(t, true, 6, now - hour, now))
        assertEquals(FetchScope.CORE, scopeFor(SyncTrigger.ALARM, true, 6, now - 6 * hour + 1, now))
    }

    @Test
    fun unknownOldOrFutureFullRunMeansAll() {
        for (t in background) {
            assertEquals(FetchScope.ALL, scopeFor(t, true, 6, null, now))
            assertEquals(FetchScope.ALL, scopeFor(t, true, 6, now - 6 * hour, now))
            assertEquals(FetchScope.ALL, scopeFor(t, true, 6, now + hour, now))
        }
    }
}
