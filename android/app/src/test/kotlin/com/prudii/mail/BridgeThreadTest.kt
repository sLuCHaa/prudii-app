package com.prudii.mail

import android.os.Looper
import com.prudii.mail.proto.ProtoTestBase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridges work out their states off the main thread: each of them asks the system (the clock of [AppSync] is asked in
 * `deviceState()`), and that is done again for every account and every few seconds.
 */
class BridgeThreadTest : ProtoTestBase() {
    private val main: Thread get() = Looper.getMainLooper().thread

    /** The threads that asked the clock while [flow] gave its first state. */
    private fun <T> askedBy(flow: Flow<T>): List<Thread> {
        app.clockThreads.clear()
        runBlocking { flow.first() }
        return app.clockThreads.toList()
    }

    private fun assertOffMain(what: String, threads: List<Thread>) {
        assertTrue("$what asks the device state", threads.isNotEmpty())
        assertFalse("$what is worked out on the main thread", threads.any { it === main })
    }

    @Test
    fun theStateOfTheAccountsIsWorkedOutOffTheMainThread() {
        addAccount("a")
        assertOffMain("accounts", askedBy(AccountsBridge(sync, flowOf(true)).accounts))
    }

    @Test
    fun theStateOfThisDeviceIsWorkedOutOffTheMainThread() {
        addAccount("a")
        assertOffMain("device", askedBy(AccountsBridge(sync, flowOf(true)).device))
    }

    @Test
    fun theStateOfTheSyncPageIsWorkedOutOffTheMainThread() {
        addAccount("a")
        assertOffMain("sync", askedBy(SettingsBridge(app, sync).syncAccounts))
    }

    @Test
    fun theStartValuesAreThereAtOnceOnTheCallingThread() {
        addAccount("a")
        val accounts = AccountsBridge(sync, flowOf(true))
        app.clockThreads.clear()
        assertEquals(listOf("a"), accounts.accountsNow().map { it.id })
        assertTrue(accounts.deviceNow().online)
        val settings = SettingsBridge(app, sync).now()
        assertEquals(listOf("a"), settings?.accounts?.map { it.id })
        // They are the answer of the moment, not a wait for the flows.
        // (Other threads of the sync may ask the clock meanwhile, so the calling thread must be among them, not the only one.)
        assertTrue(app.clockThreads.any { it === main })
    }

    @Test
    fun theStartValuesAreWhatTheFlowsGiveFirst() {
        addAccount("a")
        addAccount("b")
        val accounts = AccountsBridge(sync, flowOf(true))
        assertEquals(runBlocking { accounts.accounts.first() }, accounts.accountsNow())
        assertEquals(runBlocking { accounts.device.first() }, accounts.deviceNow())
        val settings = SettingsBridge(app, sync)
        assertEquals(runBlocking { settings.accounts.first() }, settings.now()?.accounts)
        assertEquals(runBlocking { settings.syncAccounts.first() }, settings.now()?.sync)
    }
}
