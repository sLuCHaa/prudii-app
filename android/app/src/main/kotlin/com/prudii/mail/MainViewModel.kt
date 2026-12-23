package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

private const val ACCOUNTS = "accounts"
private const val SETUP = "setup"
private const val SESSION = "setupSession"
private const val SIGN_AGAIN = "signAgain"
private const val ACCOUNTS_SESSION = "accountsSession"

/** Where the mail list, the notification and the band send the user on the account screen. */
internal interface AccountTargets {
    fun openAccounts()

    /** Opens "Sign in again" of this account. */
    fun signInAgain(accountId: String)

    /** Opens the area "This device". */
    fun fixPause()
}

/** Which screen is shown. The setup is the first one when there is no account yet. */
internal class MainViewModel(private val saved: SavedStateHandle, startWithSetup: Boolean = false) :
    ViewModel(), AccountTargets {
    val accountsOpen: StateFlow<Boolean> = saved.getStateFlow(ACCOUNTS, false)
    val setupOpen: StateFlow<Boolean> = saved.getStateFlow(SETUP, startWithSetup)

    /** Every new setup gets its own state, the old one is dropped. */
    val setupSession: Int get() = saved[SESSION] ?: 0

    /** The account the account screen opens at "Sign in again"; null: the list. */
    val signAgainOf: StateFlow<String?> = saved.getStateFlow(SIGN_AGAIN, null)

    /** Every way in gets its own account screen state, so that an old page does not come back. */
    val accountsSession: Int get() = saved[ACCOUNTS_SESSION] ?: 0

    override fun openAccounts() = showAccounts(null)

    override fun signInAgain(accountId: String) = showAccounts(accountId)

    // The list of the account screen has the area "This device" below the accounts.
    override fun fixPause() = showAccounts(null)

    private fun showAccounts(signAgain: String?) {
        saved[ACCOUNTS_SESSION] = accountsSession + 1
        saved[SIGN_AGAIN] = signAgain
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
