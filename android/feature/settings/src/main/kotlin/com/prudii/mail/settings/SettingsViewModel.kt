package com.prudii.mail.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsState(
    val accounts: List<SettingsAccount>,
    val notificationsAllowed: Boolean,
    val lockScreenDetails: Boolean,
)

class SettingsViewModel(private val host: SettingsHost) : ViewModel() {
    /** Null until the accounts are known. */
    val state: StateFlow<SettingsState?> =
        combine(host.accounts, host.notificationsAllowed, host.lockScreenDetails, ::SettingsState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sync: StateFlow<List<SyncAccount>?> = host.syncAccounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val preferences: StateFlow<Preferences> = host.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Preferences())

    private val use = MutableStateFlow<StorageUse?>(null)
    val storage: StateFlow<StorageUse?> = use

    fun measureStorage() {
        viewModelScope.launch { use.value = host.storageUse() }
    }

    fun clearAttachments() {
        viewModelScope.launch {
            host.clearAttachments()
            use.value = host.storageUse()
        }
    }

    fun setDarkMode(mode: DarkMode) = host.setDarkMode(mode)
    fun setPalette(palette: Palette) = host.setPalette(palette)
    fun setSwipe(right: Boolean, action: SwipeAction) = host.setSwipe(right, action)
    fun setStripTracking(on: Boolean) = host.setStripTracking(on)
    fun setRemoteImages(accountId: String, on: Boolean) = host.setRemoteImages(accountId, on)

    fun fetchAll() = host.fetchAll()
    fun setNotify(accountId: String, on: Boolean) = host.setNotify(accountId, on)
    fun setLockScreenDetails(on: Boolean) = host.setLockScreenDetails(on)
    fun openChannel(accountId: String) = host.openChannel(accountId)
    fun askForNotifications() = host.askForNotifications()
}
