package com.prudii.mail

import android.app.NotificationChannel
import android.app.NotificationManager
import com.prudii.mail.accounts.NotifyUi
import com.prudii.mail.proto.ProtoTestBase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class AccountsBridgeTest : ProtoTestBase() {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val bridge get() = AccountsBridge(sync, flowOf(true))

    @Before
    fun allowNotifications() = shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

    private fun notify(id: String) = runBlocking { bridge.accounts.first() }.single { it.id == id }.notify

    private fun note(id: Long) = NewMailNote(id, "Anna", "anna@example.test", "Hello $id", "preview $id", 1_000L + id)

    private fun shown(id: String, vararg notes: Long) =
        sync.notifier.show(id, id, 0, notes.map { note(it) })

    @Test
    fun onByDefaultAndSwitchedOffAndOnAgain() {
        addAccount("a")
        assertEquals(NotifyUi.ON, notify("a"))
        bridge.setNotify("a", false)
        assertFalse(sync.settings.notify("a"))
        assertEquals(NotifyUi.OFF, notify("a"))
        bridge.setNotify("a", true)
        assertTrue(sync.settings.notify("a"))
        assertEquals(NotifyUi.ON, notify("a"))
    }

    @Test
    fun switchingOffTakesTheShownNotesOfThatAccountOnly() {
        addAccount("a")
        addAccount("b")
        shown("a", 1, 2)
        shown("b", 3)
        assertTrue(manager.activeNotifications.any { it.tag.startsWith("mail:") })
        bridge.setNotify("a", false)
        assertFalse(manager.activeNotifications.any { it.tag == "mails:a" })
        assertEquals(mapOf("b" to setOf(3L)), sync.notifier.shown())
    }

    @Test
    fun allOffShowsAllOffForEveryAccountWhateverTheSingleSwitchSays() {
        addAccount("a")
        addAccount("b")
        bridge.setNotify("b", false)
        sync.settings.allNotificationsOff = true
        assertEquals(NotifyUi.ALL_OFF, notify("a"))
        assertEquals(NotifyUi.ALL_OFF, notify("b"))
        sync.settings.allNotificationsOff = false
        assertEquals(NotifyUi.ON, notify("a"))
        assertEquals(NotifyUi.OFF, notify("b"))
    }

    @Test
    fun aChannelSwitchedOffInAndroidIsBlockedAndOnlyForThatAccount() {
        addAccount("a")
        addAccount("b")
        shown("a", 1)
        shown("b", 2)
        assertFalse(sync.notifier.channelBlocked("a"))
        manager.createNotificationChannel(NotificationChannel("mail:a", "a", NotificationManager.IMPORTANCE_NONE))
        assertTrue(sync.notifier.channelBlocked("a"))
        assertFalse(sync.notifier.channelBlocked("b"))
        assertEquals(NotifyUi.BLOCKED, notify("a"))
        assertEquals(NotifyUi.ON, notify("b"))
    }

    @Test
    fun noChannelYetIsNotBlocked() {
        addAccount("a")
        assertFalse(sync.notifier.channelBlocked("a"))
    }

    @Test
    fun androidBlockingWinsOverAllOffAndTheSwitch() {
        addAccount("a")
        shown("a", 1)
        manager.createNotificationChannel(NotificationChannel("mail:a", "a", NotificationManager.IMPORTANCE_NONE))
        sync.settings.allNotificationsOff = true
        assertEquals(NotifyUi.BLOCKED, notify("a"))
    }

    @Test
    fun withoutThePermissionEveryAccountIsBlocked() {
        addAccount("a")
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(NotifyUi.BLOCKED, notify("a"))
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(NotifyUi.ON, notify("a"))
    }

    @Test
    fun theLastFetchTimeIsPassedOn() {
        addAccount("a")
        pass(20)
        sync.fetch("a")
        val ui = runBlocking { bridge.accounts.first() }.single { it.id == "a" }
        assertEquals(account("a").account.lastRunAt, ui.lastRunAt)
    }
}
