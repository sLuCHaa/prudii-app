package com.prudii.mail

import android.app.NotificationManager
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.proto.ProtoTestBase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBridgeTest : ProtoTestBase() {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val tags get() = manager.activeNotifications.map { it.tag }
    private val bridge get() = SettingsBridge(app, sync)

    private fun fetched(id: String) {
        app.imap.answer = { FolderState(1, 2, 1) }
        addAccount(id)
        pass(20)
        app.imap.answer = { FolderState(1, 4, 3) }
        sync.fetch(id)
    }

    @Test
    fun switchingOffRemovesTheRunningNotesOfThatAccountOnly() {
        fetched("a")
        fetched("b")
        assertTrue(tags.any { it == "mails:a" } && tags.any { it == "mails:b" })
        bridge.setNotify("a", false)
        assertFalse(sync.settings.notify("a"))
        assertTrue(tags.none { it == "mails:a" })
        assertEquals(2, sync.notifier.shown()["b"]?.size)
        assertEquals(null, sync.notifier.shown()["a"])
        // The channel stays: switching on again needs no new set-up.
        assertTrue(manager.getNotificationChannel("mail:a") != null)
    }

    @Test
    fun theStateFollowsTheSwitches() = runBlocking {
        fetched("a")
        val host = bridge
        assertTrue(host.accounts.first().single().notify)
        host.setNotify("a", false)
        assertFalse(host.accounts.first().single().notify)
        assertFalse(host.lockScreenDetails.first())
        host.setLockScreenDetails(true)
        assertTrue(host.lockScreenDetails.first())
        assertTrue(sync.settings.lockScreenDetails)
    }

    @Test
    fun aSwitchedOffChannelShowsAsBlocked() = runBlocking {
        fetched("a")
        assertFalse(bridge.accounts.first().single().channelBlocked)
        manager.deleteNotificationChannel("mail:a")
        manager.createNotificationChannel(
            android.app.NotificationChannel("mail:a", "a", NotificationManager.IMPORTANCE_NONE),
        )
        assertTrue(bridge.accounts.first().single().channelBlocked)
    }
}
