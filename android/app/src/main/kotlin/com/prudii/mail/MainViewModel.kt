package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

private const val ACCOUNTS = "accounts"
private const val SETUP = "setup"
private const val SESSION = "setupSession"

/** Which screen is shown. The setup is the first one when there is no account yet. */
internal class MainViewModel(private val saved: SavedStateHandle, startWithSetup: Boolean = false) : ViewModel() {
    val accountsOpen: StateFlow<Boolean> = saved.getStateFlow(ACCOUNTS, false)
    val setupOpen: StateFlow<Boolean> = saved.getStateFlow(SETUP, startWithSetup)

    /** Every new setup gets its own state, the old one is dropped. */
    val setupSession: Int get() = saved[SESSION] ?: 0

    fun openAccounts() {
        saved[SETUP] = false
        saved[ACCOUNTS] = true
    }

    fun closeAccounts() {
        saved[ACCOUNTS] = false
    }

    fun openSetup() {
        saved[SESSION] = setupSession + 1
        saved[SETUP] = true
    }

    fun closeSetup() {
        saved[SETUP] = false
    }
}
