package com.prudii.mail.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The pages of the settings; the strings are the keys kept in the navigation stack. */
object SettingsPages {
    const val NOTIFICATIONS = "notifications"
    const val SYNC = "sync"
    const val DISPLAY = "display"
    const val SWIPE = "swipe"
    const val PRIVACY = "privacy"
    const val STORAGE = "storage"
    const val IMPORT = "import"
    const val UPDATES = "updates"
}

/** The list of the settings pages. */
@Composable
internal fun SettingsPage(onOpen: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, importAvailable: Boolean = false, updatesAvailable: Boolean = false) {
    SettingsScaffold(stringResource(R.string.settings_title), onBack, modifier) {
        PageRow(stringResource(R.string.notif_title), stringResource(R.string.settings_notifications_text)) { onOpen(SettingsPages.NOTIFICATIONS) }
        PageRow(stringResource(R.string.sync_title), stringResource(R.string.settings_sync_text)) { onOpen(SettingsPages.SYNC) }
        PageRow(stringResource(R.string.display_title), stringResource(R.string.settings_display_text)) { onOpen(SettingsPages.DISPLAY) }
        PageRow(stringResource(R.string.swipe_title), stringResource(R.string.settings_swipe_text)) { onOpen(SettingsPages.SWIPE) }
        PageRow(stringResource(R.string.privacy_title), stringResource(R.string.settings_privacy_text)) { onOpen(SettingsPages.PRIVACY) }
        PageRow(stringResource(R.string.storage_title), stringResource(R.string.settings_storage_text)) { onOpen(SettingsPages.STORAGE) }
        if (importAvailable) {
            PageRow(stringResource(R.string.import_title), stringResource(R.string.settings_import_text)) { onOpen(SettingsPages.IMPORT) }
        }
        if (updatesAvailable) {
            PageRow(stringResource(R.string.update_title), stringResource(R.string.settings_updates_text)) { onOpen(SettingsPages.UPDATES) }
        }
    }
}

/** The way into the settings from the list of accounts. */
@Composable
fun SettingsEntry(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings_title)) }
}

/** Shows the page named by [page] (a [SettingsPages] key); null or an unknown key shows the list. */
@Composable
fun SettingsRoute(
    model: SettingsViewModel,
    page: String?,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (page) {
        SettingsPages.NOTIFICATIONS -> NotificationsRoute(model, onBack, modifier)
        SettingsPages.SYNC -> SyncRoute(model, onBack, modifier)
        SettingsPages.DISPLAY -> DisplayRoute(model, onBack, modifier)
        SettingsPages.SWIPE -> SwipeRoute(model, onBack, modifier)
        SettingsPages.PRIVACY -> PrivacyRoute(model, onBack, modifier)
        SettingsPages.STORAGE -> StorageRoute(model, onBack, modifier)
        SettingsPages.IMPORT -> if (model.importAvailable) ImportRoute(model, onBack, modifier) else SettingsPage(onOpen, onBack, modifier)
        SettingsPages.UPDATES -> if (model.updatesAvailable) UpdateRoute(model, onBack, modifier) else SettingsPage(onOpen, onBack, modifier, model.importAvailable)
        else -> SettingsPage(onOpen, onBack, modifier, model.importAvailable, model.updatesAvailable)
    }
}
