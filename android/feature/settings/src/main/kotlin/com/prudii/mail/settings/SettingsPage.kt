package com.prudii.mail.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The pages of the settings; the strings are the keys kept in the navigation stack. */
object SettingsPages {
    const val INBOX = "inbox"

    /** Held by the writing page now; a saved stack may still have the key. */
    const val SIGNATURES = "signatures"
    const val APPEARANCE = "appearance"
    const val SIDEBAR = "sidebar"
    const val READING = "reading"
    const val WRITING = "writing"
    const val NOTIFICATIONS = "notifications"
    const val STORAGE = "storage"
    const val UPDATES = "updates"
    const val ABOUT = "about"

    /** Reached from the about page. */
    const val LICENSE = "license"

    /** Reached from the about page. */
    const val LICENSES = "licenses"

    /** Reached from the storage page. */
    const val IMPORT = "import"

    /** Reached from the storage page. */
    const val EXPORT = "export"

    // Keys of earlier versions: a saved back stack may still hold them.
    const val SYNC = "sync"
    const val DISPLAY = "display"
    const val SWIPE = "swipe"
    const val PRIVACY = "privacy"

    /** The page that now holds what [page] held; null and unknown keys give null (the list). */
    fun canonical(page: String?): String? = when (page) {
        SYNC -> NOTIFICATIONS
        SIGNATURES -> WRITING
        DISPLAY -> APPEARANCE
        SWIPE -> INBOX
        PRIVACY -> READING
        INBOX, APPEARANCE, SIDEBAR, READING, WRITING, NOTIFICATIONS, STORAGE, UPDATES, ABOUT, LICENSE, LICENSES, IMPORT, EXPORT -> page
        else -> null
    }
}

/**
 * Shows the page named by [page] (a [SettingsPages] key, also an old one). [overview] stands in for null, an unknown key and a
 * page this build does not have. Without [arrow] the page has none, because "back" leads out of the settings. [onOpenFetch]
 * opens the fetch choice of an account. [device] and [diagnosticsFooter] are parts of the notifications page that the app adds:
 * the settings of this device and, in the test version, the log.
 */
@Composable
fun SettingsRoute(
    model: SettingsViewModel,
    page: String?,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSignature: (String) -> Unit = {},
    onOpenFetch: (String) -> Unit = {},
    arrow: Boolean = true,
    device: @Composable () -> Unit = {},
    diagnosticsFooter: (@Composable () -> Unit)? = null,
    overview: @Composable () -> Unit,
) {
    val back = onBack.takeIf { arrow }
    when (SettingsPages.canonical(page)) {
        SettingsPages.INBOX -> InboxRoute(model, back, modifier)
        SettingsPages.APPEARANCE -> LookRoute(model, back, modifier)
        SettingsPages.SIDEBAR -> SidebarRoute(model, back, modifier)
        SettingsPages.READING -> ReadingRoute(model, back, modifier)
        SettingsPages.WRITING -> WritingRoute(model, back, onOpenSignature, modifier)
        SettingsPages.NOTIFICATIONS -> NotificationsRoute(model, back, modifier, onOpenFetch, device, diagnosticsFooter)
        SettingsPages.STORAGE -> StorageRoute(model, back, modifier, onOpenImport = { onOpen(SettingsPages.IMPORT) }, onOpenExport = { onOpen(SettingsPages.EXPORT) })
        // Always with an arrow: it lies above the storage page.
        SettingsPages.IMPORT -> if (model.importAvailable) ImportRoute(model, onBack, modifier) else overview()
        SettingsPages.EXPORT -> if (model.exportAvailable) ExportRoute(model, onBack, modifier) else overview()
        SettingsPages.UPDATES -> if (model.updatesAvailable) UpdateRoute(model, back, modifier) else overview()
        SettingsPages.ABOUT -> AboutRoute(back, onOpen, modifier)
        // Always with an arrow: they lie above the about page.
        SettingsPages.LICENSE -> LicenseRoute(onBack, modifier)
        SettingsPages.LICENSES -> ThirdPartyRoute(onBack, modifier)
        else -> overview()
    }
}
