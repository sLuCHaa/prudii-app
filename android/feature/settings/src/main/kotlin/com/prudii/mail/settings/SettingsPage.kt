package com.prudii.mail.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The pages of the settings; the strings are the keys kept in the navigation stack. */
object SettingsPages {
    const val INBOX = "inbox"
    const val SIGNATURES = "signatures"
    const val APPEARANCE = "appearance"
    const val READING = "reading"
    const val WRITING = "writing"
    const val NOTIFICATIONS = "notifications"
    const val STORAGE = "storage"
    const val UPDATES = "updates"

    /** Reached from the storage page. */
    const val IMPORT = "import"

    // Keys of earlier versions: a saved back stack may still hold them.
    const val SYNC = "sync"
    const val DISPLAY = "display"
    const val SWIPE = "swipe"
    const val PRIVACY = "privacy"

    /** The page that now holds what [page] held; null and unknown keys give null (the list). */
    fun canonical(page: String?): String? = when (page) {
        SYNC -> NOTIFICATIONS
        DISPLAY -> APPEARANCE
        SWIPE -> INBOX
        PRIVACY -> READING
        INBOX, SIGNATURES, APPEARANCE, READING, WRITING, NOTIFICATIONS, STORAGE, UPDATES, IMPORT -> page
        else -> null
    }
}

/** The list of the settings pages. */
@Composable
internal fun SettingsPage(onOpen: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, updatesAvailable: Boolean = false) {
    SettingsScaffold(stringResource(R.string.settings_title), onBack, modifier) {
        PageRow(stringResource(R.string.inbox_title), stringResource(R.string.settings_swipe_text)) { onOpen(SettingsPages.INBOX) }
        PageRow(stringResource(R.string.signatures_title), stringResource(R.string.settings_signatures_text)) { onOpen(SettingsPages.SIGNATURES) }
        PageRow(stringResource(R.string.display_title), stringResource(R.string.settings_display_text)) { onOpen(SettingsPages.APPEARANCE) }
        PageRow(stringResource(R.string.page_reading), stringResource(R.string.settings_privacy_text)) { onOpen(SettingsPages.READING) }
        PageRow(stringResource(R.string.writing_title), stringResource(R.string.settings_writing_text)) { onOpen(SettingsPages.WRITING) }
        PageRow(stringResource(R.string.page_notifications), stringResource(R.string.settings_sync_text)) { onOpen(SettingsPages.NOTIFICATIONS) }
        PageRow(stringResource(R.string.page_storage), stringResource(R.string.settings_storage_text)) { onOpen(SettingsPages.STORAGE) }
        if (updatesAvailable) {
            PageRow(stringResource(R.string.update_title), stringResource(R.string.settings_updates_text)) { onOpen(SettingsPages.UPDATES) }
        }
    }
}

/** One row for each account; a click opens the signature of that account. */
@Composable
internal fun SignaturesPage(accounts: List<SettingsAccount>, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    SettingsScaffold(stringResource(R.string.signatures_title), onBack, modifier) {
        if (accounts.isEmpty()) Text(stringResource(R.string.signatures_empty), style = MaterialTheme.typography.bodyMedium)
        for (account in accounts) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { onOpen(account.id) }.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp).clip(CircleShape).background(Color(account.color)))
                Column(Modifier.weight(1f)) {
                    Text(account.title, style = MaterialTheme.typography.titleMedium)
                    Text(account.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Name and signature belong to the account: the page says so and leads to the signatures. */
@Composable
internal fun WritingPage(
    onBack: () -> Unit,
    onSignatures: () -> Unit,
    modifier: Modifier = Modifier,
    prefs: Preferences = Preferences(),
    onUndoSeconds: (Int) -> Unit = {},
    onFont: (com.prudii.mail.ui.ComposeFont) -> Unit = {},
    onSize: (Int) -> Unit = {},
) {
    SettingsScaffold(stringResource(R.string.writing_title), onBack, modifier) {
        Text(stringResource(R.string.writing_text), style = MaterialTheme.typography.bodyMedium)
        PageRow(stringResource(R.string.signatures_title), stringResource(R.string.settings_signatures_text), onSignatures)
        ChoiceGroup(
            stringResource(R.string.writing_undo),
            com.prudii.mail.ui.UNDO_SECONDS.map {
                it to if (it == 0) stringResource(R.string.writing_undo_none) else stringResource(R.string.writing_undo_seconds, it)
            },
            prefs.undoSendSeconds, onUndoSeconds,
        )
        ChoiceGroup(stringResource(R.string.writing_font), com.prudii.mail.ui.ComposeFont.entries.map { it to it.label }, prefs.composeFont, onFont)
        ChoiceGroup(
            stringResource(R.string.writing_size),
            com.prudii.mail.ui.COMPOSE_SIZES.map { it to stringResource(R.string.writing_size_pt, it) }, prefs.composeSizePt, onSize,
        )
    }
}

/** The way into the settings from the list of accounts. */
@Composable
fun SettingsEntry(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings_title)) }
}

/** Shows the page named by [page] (a [SettingsPages] key, also an old one); null or an unknown key shows the list. */
@Composable
fun SettingsRoute(
    model: SettingsViewModel,
    page: String?,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSignature: (String) -> Unit = {},
) {
    when (SettingsPages.canonical(page)) {
        SettingsPages.INBOX -> InboxRoute(model, onBack, modifier)
        SettingsPages.SIGNATURES -> {
            val state by model.state.collectAsStateWithLifecycle()
            SignaturesPage(state?.accounts.orEmpty(), onBack, onOpenSignature, modifier)
        }
        SettingsPages.APPEARANCE -> DisplayRoute(model, onBack, modifier)
        SettingsPages.READING -> PrivacyRoute(model, onBack, modifier)
        SettingsPages.WRITING -> {
            val prefs by model.preferences.collectAsStateWithLifecycle()
            WritingPage(
                onBack, { onOpen(SettingsPages.SIGNATURES) }, modifier, prefs,
                model::setUndoSendSeconds, model::setComposeFont, model::setComposeSizePt,
            )
        }
        SettingsPages.NOTIFICATIONS -> NotificationsRoute(model, onBack, modifier)
        SettingsPages.STORAGE -> StorageRoute(model, onBack, modifier, onOpenImport = { onOpen(SettingsPages.IMPORT) })
        SettingsPages.IMPORT -> if (model.importAvailable) ImportRoute(model, onBack, modifier) else SettingsPage(onOpen, onBack, modifier, model.updatesAvailable)
        SettingsPages.UPDATES -> if (model.updatesAvailable) UpdateRoute(model, onBack, modifier) else SettingsPage(onOpen, onBack, modifier)
        else -> SettingsPage(onOpen, onBack, modifier, model.updatesAvailable)
    }
}
