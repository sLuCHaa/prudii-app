package com.prudii.mail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.orderedBy
import com.prudii.mail.settings.SidebarAccount
import com.prudii.mail.settings.SidebarFolder
import com.prudii.mail.settings.SidebarUi
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.settings.BatteryChoices
import com.prudii.mail.settings.Preferences
import com.prudii.mail.settings.StorageUse
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize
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
import com.prudii.mail.settings.SettingsNow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Connects the settings pages with [AppSync] and the system; it only passes things on. What is watched is worked out off the main
 * thread: every state reads the settings and asks the system, also while a page is on its way in.
 */
internal class SettingsBridge(
    private val context: Context,
    private val sync: AppSync,
    openSignIn: (String) -> Unit = {},
) : SettingsHost {
    override val importer: com.prudii.mail.settings.ImportHost = sync.importBridge(openSignIn)
    override val exporter: com.prudii.mail.settings.ExportHost = sync.exportBridge()
    override val updater: com.prudii.mail.settings.UpdateHost? = updateHost(context, sync)

    /** The settings are a file and Android's channels cannot be watched: every change here counts up. */
    private val changes = MutableStateFlow(0)

    override val accounts: Flow<List<SettingsAccount>> = combine(sync.states, changes, sync.settings.changes) { state, _, _ -> accountsIn(state) }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun accountsIn(state: AppState) = state.accounts.map {
        val account = it.account
        SettingsAccount(
            id = account.id, title = account.title, address = account.address,
            color = account.color ?: ACCOUNT_COLORS.first(), kind = account.server.kind,
            notify = sync.settings.notify(account.id),
            channelBlocked = sync.notifier.channelBlocked(account.id),
            remoteImages = sync.settings.remoteImages(account.id), wifiOnly = account.wifiOnly,
        )
    }

    override fun now(): SettingsNow = sync.currentState().let {
        SettingsNow(
            accountsIn(it), it.notificationsAllowed, sync.settings.lockScreenDetails, syncIn(it), preferencesNow(), sync.batteryChoices(),
        )
    }

    private val signatureReads = MutableStateFlow(0)

    /** Plain text beats nothing, HTML beats both, as when writing: the HTML file is the one that goes out. Reads on the IO thread. */
    override val signatures: Flow<Map<String, com.prudii.mail.settings.SignatureHint>> =
        combine(sync.states, sync.settings.changes, signatureReads) { state, _, _ -> state.accounts.map { it.account.id } }
            .map { ids ->
                withContext(Dispatchers.IO) {
                    ids.associateWith { id ->
                        val plain = sync.settings.sender(id).signature
                        when {
                            sync.signatures.html(id) != null -> com.prudii.mail.settings.SignatureHint.Html
                            plain.isNotBlank() -> com.prudii.mail.settings.SignatureHint.Text(signatureStart(plain))
                            else -> com.prudii.mail.settings.SignatureHint.None
                        }
                    }
                }
            }.distinctUntilChanged()

    override fun refreshSignatures() = signatureReads.update { it + 1 }

    override val notificationsAllowed: Flow<Boolean> = combine(sync.states, changes) { state, _ -> state.notificationsAllowed }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override val lockScreenDetails: Flow<Boolean> = changes.map { sync.settings.lockScreenDetails }.distinctUntilChanged()

    override val syncAccounts: Flow<List<SyncAccount>> = combine(sync.states, changes) { state, _ -> syncIn(state) }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun syncIn(state: AppState): List<SyncAccount> {
        val device = sync.core.deviceState()
        val waiting = sync.waitingForWifi()
        return state.accounts.map {
            val account = it.account
            val schedule = account.schedule()
            val paced = currentMinutes(schedule, device) != null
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
                run = it.run,
            )
        }
    }

    /** The order as the sidebar shows it: the accounts of the list, their own folders of the database, the saved places. */
    override val sidebar: Flow<SidebarUi> =
        combine(sync.states, sync.mail.repository.folders(), sync.settings.changes) { state, rows, _ ->
            val order = sync.settings.sidebarOrder(state.accounts.map { it.account.id })
            var moved = order.folders != DEFAULT_FOLDER_ORDER || sync.accountsReordered
            val accounts = state.accounts.map {
                val account = it.account
                val own = rows.filter { row -> row.accountId == account.id && row.role == FolderRole.CUSTOM }.sortedBy { row -> row.id }
                val shown = own.orderedBy(order.own[account.id].orEmpty()) { row -> row.path }
                if (shown != own) moved = true
                SidebarAccount(
                    account.id, account.title, account.color ?: ACCOUNT_COLORS.first(),
                    shown.map { row -> SidebarFolder(row.path, row.name) },
                )
            }
            SidebarUi(order.folders, accounts, moved)
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun setFolderOrder(order: List<FolderRole>) { sync.settings.folderOrder = order }

    override fun setAccountOrder(ids: List<String>) = sync.reorderAccounts(ids)

    override fun setOwnFolders(accountId: String, paths: List<String>) = sync.settings.arrangeOwnFolders(accountId, paths)

    override fun resetSidebar() {
        sync.settings.resetFolderOrder()
        sync.resetAccountOrder()
    }

    override val preferences: Flow<Preferences> = sync.settings.changes.map { preferencesNow() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override val battery: Flow<BatteryChoices> = changes.map { sync.batteryChoices() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun setBattery(choices: BatteryChoices) {
        sync.setBattery(choices)
        changes.update { it + 1 }
    }

    private fun preferencesNow() =
        Preferences(
            darkMode = sync.settings.darkMode, accent = sync.settings.accent, dynamicAvailable = dynamicPaletteAvailable(),
            density = sync.settings.density, clock = sync.settings.clock, mailTextSize = sync.settings.mailTextSize,
            languageAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            swipeRight = sync.settings.swipeRight, swipeLeft = sync.settings.swipeLeft, stripTracking = sync.settings.stripTracking,
            hideStarred = sync.settings.hideStarredInInbox, countAllFolders = sync.settings.countAllFolders,
            countCleanup = sync.settings.countCleanup, countStarred = sync.settings.countStarred, mailSort = sync.settings.mailSort,
            undoSendSeconds = sync.settings.undoSendSeconds, composeFont = sync.settings.composeFont,
            composeSizePt = sync.settings.composeSizePt, allNotificationsOff = sync.settings.allNotificationsOff,
        )

    override fun setDarkMode(mode: DarkMode) { sync.settings.darkMode = mode }

    override fun setAccent(accent: Accent) { sync.settings.accent = accent }

    override fun setDensity(density: Density) { sync.settings.density = density }

    override fun setClock(clock: ClockMode) { sync.settings.clock = clock }

    override fun setMailTextSize(size: MailTextSize) { sync.settings.mailTextSize = size }

    // The per-app language page exists from Android 13; the row is not offered before.
    override fun openLanguageSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val intent = Intent(Settings.ACTION_APP_LOCALE_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // No such page on this device: the row does nothing.
        }
    }

    override fun setUndoSendSeconds(seconds: Int) { sync.settings.undoSendSeconds = seconds }

    override fun setComposeFont(font: com.prudii.mail.ui.ComposeFont) { sync.settings.composeFont = font }

    override fun setComposeSizePt(sizePt: Int) { sync.settings.composeSizePt = sizePt }

    /** The account choices stay as they are; the running notes of all accounts go when the switch is turned on. */
    override fun setAllNotificationsOff(off: Boolean) {
        sync.settings.allNotificationsOff = off
        if (off) sync.currentState().accounts.forEach { sync.notifier.cancelAccount(it.account.id) }
        changes.update { it + 1 }
    }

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
        sync.setNotify(accountId, on)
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

/** The beginning of a plain signature for a line of the settings: the lines joined, not longer than a line can hold. */
internal fun signatureStart(text: String): String =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ").take(SIGNATURE_START)

private const val SIGNATURE_START = 100
