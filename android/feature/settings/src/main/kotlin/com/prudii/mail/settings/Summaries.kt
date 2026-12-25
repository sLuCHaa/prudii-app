package com.prudii.mail.settings

import android.content.res.Resources
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.DarkMode

// What the overview says below the name of a page: how the page is set now. Null: there is nothing to say.

internal fun inboxSummary(texts: Resources, prefs: Preferences): String =
    texts.getString(R.string.sum_inbox, texts.getString(swipeName(prefs.swipeRight)), texts.getString(swipeName(prefs.swipeLeft)))

internal fun readingSummary(texts: Resources, prefs: Preferences, accounts: List<SettingsAccount>): String {
    val size = prefs.mailTextSize.percent
    if (accounts.isEmpty()) return texts.getString(R.string.sum_text, size)
    return texts.getQuantityString(R.plurals.sum_reading, accounts.size, size, accounts.count { it.remoteImages }, accounts.size)
}

internal fun writingSummary(texts: Resources, prefs: Preferences): String =
    if (prefs.undoSendSeconds == 0) texts.getString(R.string.sum_writing_now, prefs.composeFont.label, prefs.composeSizePt)
    else texts.getString(R.string.sum_writing, prefs.composeFont.label, prefs.composeSizePt, prefs.undoSendSeconds)

internal fun lookSummary(texts: Resources, prefs: Preferences): String {
    val mode = when (prefs.darkMode) {
        DarkMode.SYSTEM -> R.string.display_mode_system
        DarkMode.LIGHT -> R.string.display_mode_light
        DarkMode.DARK -> R.string.display_mode_dark
    }
    val color = if (prefs.accent == Accent.SYSTEM) R.string.sum_wallpaper else accentName(prefs.accent)
    return texts.getString(R.string.sum_look, texts.getString(mode), texts.getString(color))
}

internal fun sidebarSummary(texts: Resources, changed: Boolean): String =
    texts.getString(if (changed) R.string.sidebar_summary_own else R.string.sidebar_summary)

/** An account whose channel is switched off in Android does not count: it tells nothing. */
internal fun notificationsSummary(texts: Resources, state: SettingsState, prefs: Preferences): String? = when {
    !state.notificationsAllowed -> texts.getString(R.string.sum_denied)
    prefs.allNotificationsOff -> texts.getString(R.string.sum_all_off)
    state.accounts.isEmpty() -> null
    else -> {
        val telling = state.accounts.count { it.notify && !it.channelBlocked }
        texts.getQuantityString(R.plurals.sum_notify, state.accounts.size, telling, state.accounts.size)
    }
}

/** [size] writes a number of bytes. */
internal fun storageSummary(texts: Resources, use: StorageUse?, size: (Long) -> String): String =
    if (use == null) texts.getString(R.string.storage_measuring)
    else texts.getString(R.string.sum_storage, size(use.database + use.sources + use.attachments))

internal fun updateSummary(texts: Resources, versionName: String, update: UpdateUi): String =
    if (update is UpdateUi.Available) texts.getString(R.string.update_available, update.versionName)
    else texts.getString(R.string.update_version, versionName)
