package com.prudii.mail.settings

import com.prudii.mail.data.AccountKind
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

/** What the settings pages need from the app. Extended in tasks 17 to 19. */
interface SettingsHost {
    val accounts: Flow<List<SettingsAccount>>
    val notificationsAllowed: Flow<Boolean>
    val lockScreenDetails: Flow<Boolean>

    fun setNotify(accountId: String, on: Boolean)
    fun setLockScreenDetails(on: Boolean)

    /** Opens the channel of the account in the Android settings. */
    fun openChannel(accountId: String)

    /** Asks for the permission, or opens the Android settings if it cannot be asked for any more. */
    fun askForNotifications()
}
