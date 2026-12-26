package com.prudii.mail.sync

import com.prudii.mail.data.FetchScope

private const val HOUR_MILLIS = 60 * 60_000L

/**
 * What a run fetches. Opening the app and fetching by hand always get everything; background runs only the core
 * folders, until the last complete fetch is [restHours] old, unknown, or in the future (clock set back).
 */
internal fun scopeFor(trigger: String, coreFoldersOnly: Boolean, restHours: Int, lastFullAt: Long?, now: Long): FetchScope {
    if (!coreFoldersOnly) return FetchScope.ALL
    if (trigger == SyncTrigger.OPEN || trigger == SyncTrigger.MANUAL) return FetchScope.ALL
    if (lastFullAt == null || lastFullAt > now || now - lastFullAt >= restHours * HOUR_MILLIS) return FetchScope.ALL
    return FetchScope.CORE
}
