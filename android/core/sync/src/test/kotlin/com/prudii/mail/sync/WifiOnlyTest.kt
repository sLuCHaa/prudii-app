package com.prudii.mail.sync

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
class WifiOnlyTest : SyncTestBase() {
    private fun transports(vararg types: Int) {
        val manager = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        types.forEach { shadowOf(capabilities).addTransportType(it) }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    @Test
    fun mobileSkips() = testScope.runTest {
        store.put("a", wifiOnly = true)
        store.put("b")
        transports(NetworkCapabilities.TRANSPORT_CELLULAR)
        val results = core.runner.runDue(SyncTrigger.ALARM)

        assertEquals(mapOf("b" to SyncResult.Ok(0)), results)
        assertEquals(listOf("b"), syncer.calls)
        assert("no-wifi" in loggedResults)
        // A skip counts as a run: the same alarm does not come again at once.
        assertEquals(emptyMap<String, SyncResult>(), core.runner.runDue(SyncTrigger.ALARM))
        assertEquals(setOf("a"), core.pauses.waitingForWifi())
    }

    @Test
    fun userAlwaysWins() = testScope.runTest {
        store.put("a", wifiOnly = true)
        transports(NetworkCapabilities.TRANSPORT_CELLULAR)
        assertEquals(mapOf("a" to SyncResult.Ok(0)), core.runner.runAccounts(setOf("a"), SyncTrigger.MANUAL))
        assertEquals(emptySet<String>(), core.pauses.waitingForWifi())
    }

    @Test
    fun vpn() {
        fun word(vararg types: Int): String {
            val capabilities = ShadowNetworkCapabilities.newInstance()
            types.forEach { shadowOf(capabilities).addTransportType(it) }
            return networkWordOf(capabilities)
        }
        assertEquals("wifi", word(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI))
        assertEquals("mobile", word(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_CELLULAR))
        assertEquals("wifi", word(NetworkCapabilities.TRANSPORT_ETHERNET))
        assertEquals("none", networkWordOf(null))
        assertNull(null)
    }

    @Test
    fun wifiFetchesAndForgets() = testScope.runTest {
        store.put("a", wifiOnly = true)
        transports(NetworkCapabilities.TRANSPORT_CELLULAR)
        core.runner.runDue(SyncTrigger.ALARM)
        transports(NetworkCapabilities.TRANSPORT_WIFI)
        core.runner.runAccounts(core.pauses.waitingForWifi(), SyncTrigger.SERVICE)
        assertEquals(listOf("a"), syncer.calls)
        assertEquals(emptySet<String>(), core.pauses.waitingForWifi())
    }

    @Test
    fun instantFollows() {
        val schedules = listOf(
            AccountSchedule("a", AccountKind.IMAP, SyncMode.INSTANT, IdleSupport.YES, null, wifiOnly = true),
            AccountSchedule("b", AccountKind.IMAP, SyncMode.INSTANT, IdleSupport.YES, null, wifiOnly = false),
        )
        val wanted = setOf("a", "b")
        // Mobile data: the Wi-Fi-only account lets go, the other one stays.
        assertEquals(setOf("b"), idleFor(wanted, schedules, "mobile"))
        // Back on Wi-Fi (or cable, or nothing known): both connect again; the plan's own choice is untouched.
        assertEquals(wanted, idleFor(wanted, schedules, "wifi"))
        assertEquals(wanted, idleFor(wanted, schedules, "none"))
        assertEquals(setOf("b"), idleFor(setOf("b"), schedules, "mobile"))
    }
}
