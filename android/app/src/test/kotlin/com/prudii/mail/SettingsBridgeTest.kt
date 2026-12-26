package com.prudii.mail

import android.app.NotificationManager
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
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

    private fun sidebar(host: SettingsBridge) = runBlocking { host.sidebar.first() }

    /** An own folder of the server, as a fetch would have written it. */
    private fun ownFolder(accountId: String, path: String) = runBlocking {
        sync.mail.db.folderDao().insert(
            FolderEntity(
                accountId = accountId, path = path, name = path.substringAfterLast('/'), role = FolderRole.CUSTOM, selectable = true,
                uidValidity = null, syncedUpTo = null, backfillTo = null, serverUidNext = null, serverMessages = null,
                flagsCheckedAt = null, syncedAt = null,
            ),
        )
    }

    @Test
    fun theSidebarListsAccountsAndOwnFoldersUnchanged() {
        fetched("a")
        fetched("b")
        ownFolder("a", "Club")
        ownFolder("a", "Bills")
        val ui = sidebar(bridge)
        assertEquals(DEFAULT_FOLDER_ORDER, ui.folders)
        assertEquals(listOf("a", "b"), ui.accounts.map { it.id })
        assertEquals(listOf("Club", "Bills"), ui.accounts[0].folders.map { it.path })
        assertEquals(emptyList<String>(), ui.accounts[1].folders.map { it.path })
        assertFalse(ui.changed)
    }

    @Test
    fun changedFixedFoldersCountAndResetGoesBack() {
        fetched("a")
        val host = bridge
        val order = DEFAULT_FOLDER_ORDER.reversed()
        host.setFolderOrder(order)
        assertEquals(order, sidebar(host).folders)
        assertTrue(sidebar(host).changed)
        host.resetSidebar()
        assertEquals(DEFAULT_FOLDER_ORDER, sidebar(host).folders)
        assertFalse(sidebar(host).changed)
    }

    @Test
    fun changedOwnFoldersCountUntilTheyStandAsBefore() {
        fetched("a")
        ownFolder("a", "Club")
        ownFolder("a", "Bills")
        val host = bridge
        host.setOwnFolders("a", listOf("Bills", "Club"))
        assertEquals(listOf("Bills", "Club"), sidebar(host).accounts.single().folders.map { it.path })
        assertTrue(sidebar(host).changed)
        host.setOwnFolders("a", listOf("Club", "Bills"))
        assertFalse(sidebar(host).changed)
        host.setOwnFolders("a", listOf("Bills", "Club"))
        host.resetSidebar()
        assertEquals(listOf("Club", "Bills"), sidebar(host).accounts.single().folders.map { it.path })
        assertFalse(sidebar(host).changed)
    }

    @Test
    fun anOwnFolderThatIsMissingJustNowKeepsItsPlace() {
        fetched("a")
        ownFolder("a", "Club")
        ownFolder("a", "Bills")
        // "Gone" is saved, but has no folder just now.
        sync.settings.setOwnFolders("a", listOf("Club", "Gone", "Bills"))
        bridge.setOwnFolders("a", listOf("Bills", "Club"))
        assertEquals(listOf("Bills", "Gone", "Club"), sync.settings.ownFolders("a"))
    }

    @Test
    fun changedAccountsCountAndResetPutsThemBackTogetherWithTheFolders() {
        fetched("a")
        fetched("b")
        val host = bridge
        host.setAccountOrder(listOf("b", "a"))
        host.setFolderOrder(DEFAULT_FOLDER_ORDER.reversed())
        assertEquals(listOf("b", "a"), sidebar(host).accounts.map { it.id })
        assertTrue(sidebar(host).changed)
        host.setFolderOrder(DEFAULT_FOLDER_ORDER)
        assertTrue(sidebar(host).changed)
        host.setFolderOrder(DEFAULT_FOLDER_ORDER.reversed())
        host.resetSidebar()
        assertEquals(listOf("a", "b"), sidebar(host).accounts.map { it.id })
        assertEquals(DEFAULT_FOLDER_ORDER, sidebar(host).folders)
        assertFalse(sidebar(host).changed)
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

    @Test
    fun removingAttachmentsLeavesMailsAndSources() = runBlocking {
        fetched("a")
        val source = java.io.File(app.filesDir, "pop3/a/x.eml").apply { parentFile!!.mkdirs(); writeText("Subject: x") }
        val part = java.io.File(app.cacheDir, "parts/1/0").apply { parentFile!!.mkdirs(); writeText("attachment") }
        val before = bridge.storageUse()
        assertTrue(before.attachments > 0 && before.sources > 0 && before.database > 0)
        bridge.clearAttachments()
        assertFalse(part.exists())
        assertTrue(source.exists())
        val after = bridge.storageUse()
        assertEquals(0L, after.attachments)
        assertEquals(before.sources, after.sources)
        assertEquals(1, bridge.accounts.first().size)
    }

    @Test
    fun imagesAndSwipeFollowTheSettings() = runBlocking {
        fetched("a")
        val host = bridge
        assertFalse(host.accounts.first().single().remoteImages)
        host.setRemoteImages("a", true)
        assertTrue(host.accounts.first().single().remoteImages)
        host.setSwipe(right = true, com.prudii.mail.data.SwipeAction.NOTHING)
        assertEquals(com.prudii.mail.data.SwipeAction.NOTHING, host.preferences.first().swipeRight)
    }

    @Test
    fun global_switch_keeps_account_choices() = runBlocking {
        fetched("a")
        fetched("b")
        val host = bridge
        host.setNotify("b", false)
        host.setAllNotificationsOff(true)
        assertTrue(host.preferences.first().allNotificationsOff)
        assertEquals(mapOf("a" to true, "b" to false), host.accounts.first().associate { it.id to it.notify })
        assertTrue(tags.none { it == "mails:a" || it == "mails:b" })
        host.setAllNotificationsOff(false)
        assertFalse(host.preferences.first().allNotificationsOff)
        assertEquals(mapOf("a" to true, "b" to false), host.accounts.first().associate { it.id to it.notify })
    }

    @Test
    fun account_color_is_saved_and_kept_after_sync() = runBlocking {
        fetched("a")
        val chosen = com.prudii.mail.data.db.ACCOUNT_COLORS.last()
        sync.setLook("a", "", chosen)
        pass(20)
        assertEquals(chosen, bridge.accounts.first().single().color)
        // Another fetch rebuilds the mirror of the account; the colour stays.
        app.imap.answer = { FolderState(1, 6, 5) }
        sync.fetch("a")
        pass(20)
        assertEquals(chosen, bridge.accounts.first().single().color)
    }

    private fun watchdogMinutes(): Long? =
        androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork("sync-watchdog").get()
            .firstOrNull { !it.state.isFinished }?.periodicityInfo?.repeatIntervalMillis?.let { it / 60_000 }

    @Test
    fun batteryChoicesAreSavedAndPlanTheFetchesAnew() = runBlocking {
        exempt(true)
        fetched("a")
        sync.setIdle("a", com.prudii.mail.data.IdleSupport.YES)
        sync.setMode("a", com.prudii.mail.data.SyncMode.INSTANT)
        val host = bridge
        assertEquals(com.prudii.mail.settings.BatteryChoices(), host.battery.first())
        assertEquals(15L, watchdogMinutes())

        val sparing = com.prudii.mail.settings.BatteryChoices(
            coreFoldersOnly = true, restHours = 12, extraMinutes = 60, returnMinutes = 5, slowerInPowerSave = true,
        )
        host.setBattery(sparing)
        assertEquals(sparing, host.battery.first())
        assertEquals(sparing, host.now().battery)
        assertEquals(60, sync.core.settings.extraMinutes)
        assertEquals(60L, watchdogMinutes())

        host.setBattery(sparing.copy(extraMinutes = 30))
        assertEquals(30L, watchdogMinutes())
    }
}
