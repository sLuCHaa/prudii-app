package com.prudii.mail

import android.content.Context
import android.content.SharedPreferences

/** File "app-settings". Unknown values fall back to the default. */
class AppSettings(context: Context) {
    private val prefs: SharedPreferences = (context.applicationContext ?: context)
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun notify(accountId: String): Boolean = bool(notifyKey(accountId), true)

    fun setNotify(accountId: String, on: Boolean) = prefs.edit().putBoolean(notifyKey(accountId), on).apply()

    /** Whether the lock screen may show sender and subject. */
    var lockScreenDetails: Boolean
        get() = bool(LOCK_DETAILS, false)
        set(value) = prefs.edit().putBoolean(LOCK_DETAILS, value).apply()

    /** The account is gone: so are its settings. */
    fun forget(accountId: String) = prefs.edit().remove(notifyKey(accountId)).apply()

    private fun bool(key: String, default: Boolean): Boolean =
        try {
            prefs.getBoolean(key, default)
        } catch (_: ClassCastException) {
            default
        }

    private fun notifyKey(accountId: String) = "notify:$accountId"

    private companion object {
        const val FILE = "app-settings"
        const val LOCK_DETAILS = "lock_screen_details"
    }
}
