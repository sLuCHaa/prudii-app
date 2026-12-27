package com.prudii.mail.settings

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.backup.ImportPreview
import com.prudii.mail.data.backup.ImportProgress
import com.prudii.mail.data.backup.ImportResult
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.ComposeFont
import com.prudii.mail.ui.DEFAULT_COMPOSE_SIZE
import com.prudii.mail.ui.DEFAULT_UNDO_SECONDS
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize
import com.prudii.mail.ui.SyncRun
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SettingsAccount(
    val id: String,
    val title: String,
    val address: String,
    val color: Int,
    val kind: AccountKind,
    val notify: Boolean,
    /** The channel of the account is switched off in Android: the switch here changes nothing there. */
    val channelBlocked: Boolean,
    val remoteImages: Boolean,
    val wifiOnly: Boolean,
)

/** Why an account stands as it does on the sync page; only what is true now. */
enum class SyncStatus { FETCHING, NEEDS_LOGIN, WAITING_FOR_WIFI, FAILING, MANUAL, INSTANT, ON_TIME }

data class SyncAccount(
    val id: String,
    val title: String,
    val color: Int,
    val mode: SyncMode,
    val status: SyncStatus,
    val lastRunAt: Long?,
    /** Null if there is no planned time: by hand, instantly, or the account waits for Wi-Fi. */
    val nextRunAt: Long?,
    val wifiOnly: Boolean,
    /** What its fetches have told. */
    val run: SyncRun = SyncRun(),
)

/**
 * Look, swipe and links. [dynamicAvailable]: the colours from the wallpaper exist (Android 12 and up).
 * [languageAvailable]: Android has a language setting for each app (Android 13 and up).
 */
data class Preferences(
    val darkMode: DarkMode = DarkMode.SYSTEM,
    val accent: Accent = Accent.TERRACOTTA,
    val dynamicAvailable: Boolean = false,
    val density: Density = Density.MEDIUM,
    val clock: ClockMode = ClockMode.SYSTEM,
    val mailTextSize: MailTextSize = MailTextSize.P100,
    val languageAvailable: Boolean = false,
    val swipeRight: SwipeAction = SwipeAction.ARCHIVE,
    val swipeLeft: SwipeAction = SwipeAction.DELETE,
    val stripTracking: Boolean = true,
    val hideStarred: Boolean = false,
    val countAllFolders: Boolean = false,
    val countCleanup: Boolean = true,
    val countStarred: Boolean = false,
    val mailSort: MailSort = MailSort.DATE_DESC,
    val undoSendSeconds: Int = DEFAULT_UNDO_SECONDS,
    val composeFont: ComposeFont = ComposeFont.PRUDII,
    val composeSizePt: Int = DEFAULT_COMPOSE_SIZE,
    /** One switch above all accounts; their own choices are kept. */
    val allNotificationsOff: Boolean = false,
)

/** Bytes the app holds on the device. Only [attachments] can be removed without losing a mail. */
data class StorageUse(val database: Long, val sources: Long, val attachments: Long)

/** Taking over accounts from a desktop backup. */
interface ImportHost {
    /** Null while nothing is applied. */
    val progress: StateFlow<ImportProgress?>

    /** @throws com.prudii.mail.data.backup.BackupException; nothing is kept then. */
    suspend fun read(file: File, passphrase: CharArray?): ImportPreview

    suspend fun apply(selection: ImportSelection): ImportResult

    /** "Signatures only": which accounts on the phone would get a signature of the backup. Changes nothing. */
    suspend fun signaturePlan(): com.prudii.mail.data.backup.SignaturePlan

    /** Sets the signature of each chosen account (by ID on the phone) from the backup; returns how many. Nothing else changes. */
    suspend fun applySignatures(accountIds: Set<String>): Int

    /** Forgets what [read] kept (the passwords). */
    fun cancel()

    /** Opens the sign-in of an account that came without a login. */
    fun signIn(accountId: String)
}

/** One account in the list of what a backup holds. */
data class ExportEntry(val id: String, val title: String, val address: String)

/** [included] go into the backup; [left] (Gmail and Microsoft sign-ins) cannot, because their token does not leave the phone. */
data class ExportPlan(val included: List<ExportEntry>, val left: List<ExportEntry>)

/** Making a backup of the accounts that the desktop app can read. */
interface ExportHost {
    suspend fun plan(): ExportPlan

    /** Writes the backup encrypted with [passphrase] into [out]; returns the number of accounts. @throws java.io.IOException */
    suspend fun write(out: java.io.OutputStream, passphrase: CharArray): Int
}

/** Why an update failed, as far as the user can do something about it. */
enum class UpdateFailure { NETWORK, SPACE, INVALID, CERTIFICATE }

/** Where the check and update stand. */
sealed interface UpdateUi {
    data object Idle : UpdateUi
    data object Checking : UpdateUi
    data object UpToDate : UpdateUi

    /** The check got no usable answer (offline, no manifest, unreadable). */
    data object CheckFailed : UpdateUi
    data class Available(val versionName: String, val notes: String, val size: Long? = null) : UpdateUi
    /** [total] is -1 if the size is not known; [versionName] is the version that is loaded. */
    data class Downloading(val done: Long, val total: Long, val versionName: String = "") : UpdateUi
    data object Installing : UpdateUi
    data class Action(val intent: android.content.Intent) : UpdateUi
    /** [autoBlocker]: a Samsung phone, where the Auto Blocker is the likely cause. */
    data class Blocked(val autoBlocker: Boolean) : UpdateUi
    data class Failed(val reason: UpdateFailure) : UpdateUi
}

/** The update of the app itself. Absent in a build without the update module. */
interface UpdateHost {
    val versionName: String
    val checkDaily: StateFlow<Boolean>
    val state: StateFlow<UpdateUi>

    /** When a check last got an answer (epoch milliseconds); null: never. */
    val lastCheck: StateFlow<Long?> get() = MutableStateFlow(null)
    fun setCheckDaily(on: Boolean)
    fun check()

    /** Stops a running download; the offer stays. */
    fun cancel() = Unit

    /** Loads and installs; only called after the user tapped "Update". */
    fun update()

    /** The user is back on the page (also after the system dialog); an offer is never dropped by this. */
    fun settle()
}

/** What an account has as signature, for the line on the writing page. The text is the user's own and is never logged. */
sealed interface SignatureHint {
    data object None : SignatureHint
    data object Html : SignatureHint

    /** [first]: the beginning of the plain signature, lines joined. */
    data class Text(val first: String) : SignatureHint {
        override fun toString() = "SignatureHint.Text(redacted)"
    }
}

data class SidebarFolder(val path: String, val name: String)

/** [folders]: its own ones, in the order of the sidebar. */
data class SidebarAccount(val id: String, val title: String, val color: Int, val folders: List<SidebarFolder> = emptyList())

/** The order of the sidebar. [changed]: something stands elsewhere than without the user's doing. */
data class SidebarUi(
    val folders: List<FolderRole> = DEFAULT_FOLDER_ORDER,
    val accounts: List<SidebarAccount> = emptyList(),
    val changed: Boolean = false,
)

/** The choices of the card "Fetching and battery". The values are those of `SyncSettings`; the defaults are what the app did before. */
data class BatteryChoices(
    val coreFoldersOnly: Boolean = false,
    val restHours: Int = 6,
    val extraMinutes: Int = 15,
    val returnMinutes: Int = 0,
    val slowerInPowerSave: Boolean = false,
)

/** What the first page shows from its first frame on, before the flows of [SettingsHost] have said anything. */
class SettingsNow(
    val accounts: List<SettingsAccount>,
    val notificationsAllowed: Boolean,
    val lockScreenDetails: Boolean,
    val sync: List<SyncAccount>,
    val preferences: Preferences,
    val battery: BatteryChoices = BatteryChoices(),
)

/** What the settings pages need from the app. Extended in tasks 17 to 19. */
interface SettingsHost {
    /** Null: this build cannot take over a backup, and the page is not offered. */
    val importer: ImportHost? get() = null

    /** Null: this build cannot make a backup, and the page is not offered. */
    val exporter: ExportHost? get() = null

    /** Null: this build does not update itself, and the page is not offered. */
    val updater: UpdateHost? get() = null

    /** How things are now; null: wait for the flows. */
    fun now(): SettingsNow? = null

    val accounts: Flow<List<SettingsAccount>>
    val notificationsAllowed: Flow<Boolean>
    val lockScreenDetails: Flow<Boolean>
    val syncAccounts: Flow<List<SyncAccount>>
    val preferences: Flow<Preferences>

    val battery: Flow<BatteryChoices> get() = kotlinx.coroutines.flow.flowOf(BatteryChoices())

    /** Saves the choices and plans the fetches anew. */
    fun setBattery(choices: BatteryChoices) = Unit

    /** The signature of each account by ID; an account that is not in it has none. */
    val signatures: Flow<Map<String, SignatureHint>> get() = kotlinx.coroutines.flow.flowOf(emptyMap())

    /** Reads the signatures again: the user may have changed one on its page. */
    fun refreshSignatures() = Unit

    val sidebar: Flow<SidebarUi> get() = kotlinx.coroutines.flow.flowOf(SidebarUi())

    /** The fixed folders, for all accounts. */
    fun setFolderOrder(order: List<FolderRole>) = Unit
    fun setAccountOrder(ids: List<String>) = Unit

    /** The own folders of one account, by path. */
    fun setOwnFolders(accountId: String, paths: List<String>) = Unit

    /** Folders and accounts back to the order without the user's doing. */
    fun resetSidebar() = Unit

    fun setDarkMode(mode: DarkMode)
    fun setAccent(accent: Accent)
    fun setDensity(density: Density) = Unit
    fun setClock(clock: ClockMode) = Unit
    fun setMailTextSize(size: MailTextSize) = Unit

    /** Opens the language setting of Android for this app. */
    fun openLanguageSettings() = Unit
    fun setUndoSendSeconds(seconds: Int) = Unit
    fun setComposeFont(font: ComposeFont) = Unit
    fun setComposeSizePt(sizePt: Int) = Unit
    fun setAllNotificationsOff(off: Boolean) = Unit
    fun setSwipe(right: Boolean, action: SwipeAction)
    fun setStripTracking(on: Boolean)

    fun setHideStarred(on: Boolean)
    fun setCountAllFolders(on: Boolean) = Unit
    fun setCountCleanup(on: Boolean) = Unit
    fun setCountStarred(on: Boolean) = Unit
    fun setMailSort(sort: MailSort) = Unit
    fun setRemoteImages(accountId: String, on: Boolean)

    /** Measures the storage; may take a moment. */
    suspend fun storageUse(): StorageUse

    /** Removes the loaded attachments only: no mail, no POP3 source. */
    suspend fun clearAttachments()

    fun setNotify(accountId: String, on: Boolean)
    fun setLockScreenDetails(on: Boolean)

    /** Fetches every account now, even on mobile data: the user asked. */
    fun fetchAll()

    /** Opens the channel of the account in the Android settings. */
    fun openChannel(accountId: String)

    /** Asks for the permission, or opens the Android settings if it cannot be asked for any more. */
    fun askForNotifications()
}
