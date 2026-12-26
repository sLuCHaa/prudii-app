package com.prudii.mail.sync

import android.content.Context

/** Call [SyncScheduler.reschedule] after a change. */
class SyncSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sync-settings", Context.MODE_PRIVATE)

    /** Keep the instant service running for accounts with short intervals too. */
    var keepAlive: Boolean
        get() = prefs.getBoolean("keepAlive", false)
        set(value) = prefs.edit().putBoolean("keepAlive", value).apply()

    /** In the background only the inbox and spam are fetched; the rest every [restHours]. */
    var coreFoldersOnly: Boolean
        get() = prefs.getBoolean("coreFoldersOnly", false)
        set(value) = prefs.edit().putBoolean("coreFoldersOnly", value).apply()

    /** How often a full fetch is due when [coreFoldersOnly] is on. */
    var restHours: Int
        get() = int("restHours", REST_HOURS, DEFAULT_REST_HOURS)
        set(value) = prefs.edit().putInt("restHours", if (value in REST_HOURS) value else DEFAULT_REST_HOURS).apply()

    /** The extra check of accounts with IDLE. */
    var extraMinutes: Int
        get() = int("extraMinutes", EXTRA_MINUTES, DEFAULT_EXTRA_MINUTES)
        set(value) = prefs.edit().putInt("extraMinutes", if (value in EXTRA_MINUTES) value else DEFAULT_EXTRA_MINUTES).apply()

    /** At most one fetch per this many minutes when the app comes back; 0 is always. */
    var returnMinutes: Int
        get() = int("returnMinutes", RETURN_MINUTES, DEFAULT_RETURN_MINUTES)
        set(value) = prefs.edit().putInt("returnMinutes", if (value in RETURN_MINUTES) value else DEFAULT_RETURN_MINUTES).apply()

    /** In power save mode: no push, every account at most every 30 minutes. */
    var slowerInPowerSave: Boolean
        get() = prefs.getBoolean("slowerInPowerSave", false)
        set(value) = prefs.edit().putBoolean("slowerInPowerSave", value).apply()

    private fun int(key: String, allowed: List<Int>, default: Int): Int =
        try {
            prefs.getInt(key, default).takeIf { it in allowed } ?: default
        } catch (_: ClassCastException) {
            default
        }

    companion object {
        val REST_HOURS = listOf(3, 6, 12, 24)
        val EXTRA_MINUTES = listOf(15, 30, 60)
        val RETURN_MINUTES = listOf(0, 1, 5)
        const val DEFAULT_REST_HOURS = 6
        const val DEFAULT_EXTRA_MINUTES = 15
        const val DEFAULT_RETURN_MINUTES = 0
    }
}
