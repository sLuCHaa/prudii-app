package com.prudii.mail

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.settings.Preferences
import com.prudii.mail.settings.StorageUse
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Palette
import com.prudii.mail.ui.dynamicPaletteAvailable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.prudii.mail.settings.SettingsAccount
import com.prudii.mail.settings.SyncAccount
import com.prudii.mail.settings.SyncStatus
import com.prudii.mail.sync.currentMinutes
import com.prudii.mail.sync.plannedRunAt
import com.prudii.mail.settings.SettingsHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Connects the settings pages with [AppSync] and the system; it only passes things on. */
internal class SettingsBridge(
    private val context: Context,
    private val sync: AppSync,
    openSignIn: (String) -> Unit = {},
) : SettingsHost {
    override val importer: com.prudii.mail.settings.ImportHost = sync.importBridge(openSignIn)
    override val updater: com.prudii.mail.settings.UpdateHost? = updateHost(context, sync)

    /** The settings are a file and Android's channels cannot be watched: every change here counts up. */
    private val changes = MutableStateFlow(0)

    override val accounts: Flow<List<SettingsAccount>> = combine(sync.states, changes) { state, _ ->
        val manager = context.getSystemService(NotificationManager::class.java)
        state.accounts.map {
            val account = it.account
            SettingsAccount(
                id = account.id, title = account.title, address = account.address,
                color = account.color ?: ACCOUNT_COLORS.first(), kind = account.server.kind,
                notify = sync.settings.notify(account.id),
                channelBlocked = manager.getNotificationChannel("mail:${account.id}")?.importance == NotificationManager.IMPORTANCE_NONE,
                remoteImages = sync.settings.remoteImages(account.id), wifiOnly = account.wifiOnly,
            )
        }
    }.distinctUntilChanged()

    override val notificationsAllowed: Flow<Boolean> = combine(sync.states, changes) { state, _ -> state.notificationsAllowed }
        .distinctUntilChanged()

    override val lockScreenDetails: Flow<Boolean> = changes.map { sync.settings.lockScreenDetails }.distinctUntilChanged()

    override val syncAccounts: Flow<List<SyncAccount>> = combine(sync.states, changes) { state, _ ->
        val device = sync.core.deviceState()
        val waiting = sync.waitingForWifi()
        state.accounts.map {
            val account = it.account
            val schedule = account.schedule()
            val paced = currentMinutes(schedule, device.unrestricted) != null
            val status = when {
                it.fetching -> SyncStatus.FETCHING
                it.needsLogin -> SyncStatus.NEEDS_LOGIN
                account.wifiOnly && account.id in waiting -> SyncStatus.WAITING_FOR_WIFI
                it.outcome?.isTrouble == true -> SyncStatus.FAILING
                account.mode == SyncMode.MANUAL -> SyncStatus.MANUAL
                !paced -> SyncStatus.INSTANT
                else -> SyncStatus.ON_TIME
            }
            SyncAccount(
                id = account.id, title = account.title, color = account.color ?: ACCOUNT_COLORS.first(), mode = account.mode,
                status = status, lastRunAt = account.lastRunAt,
                nextRunAt = if (paced) plannedRunAt(schedule, device) else null, wifiOnly = account.wifiOnly,
            )
        }
    }.distinctUntilChanged()

    override val preferences: Flow<Preferences> = sync.settings.changes.map {
        Preferences(
            darkMode = sync.settings.darkMode, palette = sync.settings.palette, dynamicAvailable = dynamicPaletteAvailable(),
            swipeRight = sync.settings.swipeRight, swipeLeft = sync.settings.swipeLeft, stripTracking = sync.settings.stripTracking,
            hideStarred = sync.settings.hideStarredInInbox, countAllFolders = sync.settings.countAllFolders,
            countCleanup = sync.settings.countCleanup, countStarred = sync.settings.countStarred, mailSort = sync.settings.mailSort,
        )
    }.distinctUntilChanged()

    override fun setDarkMode(mode: DarkMode) { sync.settings.darkMode = mode }

    override fun setPalette(palette: Palette) { sync.settings.palette = palette }

    override fun setSwipe(right: Boolean, action: SwipeAction) {
        if (right) sync.settings.swipeRight = action else sync.settings.swipeLeft = action
    }

    override fun setStripTracking(on: Boolean) { sync.settings.stripTracking = on }

    override fun setHideStarred(on: Boolean) { sync.settings.hideStarredInInbox = on }

    override fun setCountAllFolders(on: Boolean) { sync.settings.countAllFolders = on }

    override fun setCountCleanup(on: Boolean) { sync.settings.countCleanup = on }

    override fun setCountStarred(on: Boolean) { sync.settings.countStarred = on }

    override fun setMailSort(sort: MailSort) { sync.settings.mailSort = sort }

    override fun setRemoteImages(accountId: String, on: Boolean) {
        sync.settings.setRemoteImages(accountId, on)
        changes.update { it + 1 }
    }

    override suspend fun storageUse(): StorageUse = withContext(Dispatchers.IO) {
        fun sizeOf(vararg files: File) = files.sumOf { root -> root.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        val names = listOf("prudii.db", "prudii.db-wal", "prudii.db-shm")
        StorageUse(
            database = sizeOf(*names.map { context.getDatabasePath(it) }.toTypedArray()),
            sources = sizeOf(File(context.filesDir, "pop3")),
            attachments = sync.parts.size(),
        )
    }

    // Only the part cache: mails and POP3 sources are not touched.
    override suspend fun clearAttachments() = withContext(Dispatchers.IO) { sync.parts.clear() }

    override fun fetchAll() = sync.currentState().accounts.forEach { sync.fetch(it.account.id) }

    override fun setNotify(accountId: String, on: Boolean) {
        sync.settings.setNotify(accountId, on)
        // What is on screen goes at once; the next fetch does not announce anything for this account.
        if (!on) sync.notifier.cancelAccount(accountId)
        changes.update { it + 1 }
    }

    override fun setLockScreenDetails(on: Boolean) {
        sync.settings.lockScreenDetails = on
        sync.notifier.refreshLockScreen()
        changes.update { it + 1 }
    }

    override fun openChannel(accountId: String) {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, "mail:$accountId")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!opened) context.openNotificationSettings()
    }

    override fun askForNotifications() {
        context.openNotificationSettings()
        changes.update { it + 1 }
    }
}
