package com.prudii.mail.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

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

    fun fetchAll() = host.fetchAll()
    fun setNotify(accountId: String, on: Boolean) = host.setNotify(accountId, on)
    fun setLockScreenDetails(on: Boolean) = host.setLockScreenDetails(on)
    fun openChannel(accountId: String) = host.openChannel(accountId)
    fun askForNotifications() = host.askForNotifications()
}
