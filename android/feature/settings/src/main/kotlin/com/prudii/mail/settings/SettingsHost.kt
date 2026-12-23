package com.prudii.mail.settings

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import kotlinx.coroutines.flow.Flow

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
)

/** What the settings pages need from the app. Extended in tasks 17 to 19. */
interface SettingsHost {
    val accounts: Flow<List<SettingsAccount>>
    val notificationsAllowed: Flow<Boolean>
    val lockScreenDetails: Flow<Boolean>
    val syncAccounts: Flow<List<SyncAccount>>

    fun setNotify(accountId: String, on: Boolean)
    fun setLockScreenDetails(on: Boolean)

    /** Fetches every account now, even on mobile data: the user asked. */
    fun fetchAll()

    /** Opens the channel of the account in the Android settings. */
    fun openChannel(accountId: String)

    /** Asks for the permission, or opens the Android settings if it cannot be asked for any more. */
    fun askForNotifications()
}
