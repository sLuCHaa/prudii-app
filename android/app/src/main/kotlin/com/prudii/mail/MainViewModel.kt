package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

private const val ACCOUNTS = "accounts"

/** Which screen is shown. */
internal class MainViewModel(private val saved: SavedStateHandle) : ViewModel() {
    val accountsOpen: StateFlow<Boolean> = saved.getStateFlow(ACCOUNTS, false)

    fun openAccounts() {
        saved[ACCOUNTS] = true
    }

    fun closeAccounts() {
        saved[ACCOUNTS] = false
    }
}
