package com.prudii.mail.sync

import android.content.Context

/** Call [SyncScheduler.reschedule] after a change. */
class SyncSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sync-settings", Context.MODE_PRIVATE)

    /** Keep the instant service running for accounts with short intervals too. */
    var keepAlive: Boolean
        get() = prefs.getBoolean("keepAlive", false)
        set(value) = prefs.edit().putBoolean("keepAlive", value).apply()
}
