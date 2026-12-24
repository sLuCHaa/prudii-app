package com.prudii.mail.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Palette

/** One choice out of several, each row at least 48 dp high; the group is one unit for TalkBack. */
@Composable
internal fun <T> ChoiceGroup(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    SectionTitle(title)
    Column(Modifier.selectableGroup()) {
        for ((value, label) in options) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected == value, role = Role.RadioButton, onClick = { onSelect(value) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected == value, onClick = null)
                Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, text: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, Modifier.padding(start = 12.dp))
    }
}

// ---- Appearance

@Composable
fun DisplayRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    DisplayPage(prefs, onBack, model::setDarkMode, model::setPalette, model::setHideStarred, modifier)
}

/** Dark mode and palette. "From the wallpaper" is offered only where Android has it; safety colours never follow it. */
@Composable
internal fun DisplayPage(
    prefs: Preferences,
    onBack: () -> Unit,
    onDarkMode: (DarkMode) -> Unit,
    onPalette: (Palette) -> Unit,
    onHideStarred: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(stringResource(R.string.display_title), onBack, modifier) {
        ChoiceGroup(
            stringResource(R.string.display_dark_mode),
            listOf(
                DarkMode.SYSTEM to stringResource(R.string.display_mode_system),
                DarkMode.LIGHT to stringResource(R.string.display_mode_light),
                DarkMode.DARK to stringResource(R.string.display_mode_dark),
            ),
            prefs.darkMode, onDarkMode,
        )
        val palettes = buildList {
            add(Palette.TERRACOTTA to stringResource(R.string.display_palette_terracotta))
            if (prefs.dynamicAvailable) add(Palette.SYSTEM to stringResource(R.string.display_palette_system))
        }
        ChoiceGroup(stringResource(R.string.display_palette), palettes, prefs.palette, onPalette)
        Text(
            stringResource(R.string.display_green_note), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow(stringResource(R.string.display_hide_starred), stringResource(R.string.display_hide_starred_text), prefs.hideStarred, onHideStarred)
    }
}

// ---- Swiping

@Composable
fun SwipeRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    SwipePage(prefs, onBack, model::setSwipe, modifier)
}

@Composable
internal fun SwipePage(prefs: Preferences, onBack: () -> Unit, onSwipe: (right: Boolean, SwipeAction) -> Unit, modifier: Modifier = Modifier) {
    val options = listOf(
        SwipeAction.ARCHIVE to stringResource(R.string.swipe_archive),
        SwipeAction.DELETE to stringResource(R.string.swipe_delete),
        SwipeAction.MARK_READ to stringResource(R.string.swipe_read),
        SwipeAction.NOTHING to stringResource(R.string.swipe_nothing),
    )
    SettingsScaffold(stringResource(R.string.swipe_title), onBack, modifier) {
        ChoiceGroup(stringResource(R.string.swipe_right), options, prefs.swipeRight) { onSwipe(true, it) }
        ChoiceGroup(stringResource(R.string.swipe_left), options, prefs.swipeLeft) { onSwipe(false, it) }
    }
}

// ---- Privacy

@Composable
fun PrivacyRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    PrivacyPage(prefs, state?.accounts.orEmpty(), onBack, model::setRemoteImages, model::setStripTracking, modifier)
}

/** Pictures from the internet per account and links without tracking. Trackers in mails are always blocked: no switch. */
@Composable
internal fun PrivacyPage(
    prefs: Preferences,
    accounts: List<SettingsAccount>,
    onBack: () -> Unit,
    onImages: (String, Boolean) -> Unit,
    onStrip: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(stringResource(R.string.privacy_title), onBack, modifier) {
        Text(stringResource(R.string.privacy_trackers), style = MaterialTheme.typography.bodyMedium)
        SectionTitle(stringResource(R.string.privacy_images_title))
        Text(
            stringResource(R.string.privacy_images_text), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (account in accounts) SwitchRow(account.title, account.address, account.remoteImages) { onImages(account.id, it) }
        SectionTitle(stringResource(R.string.privacy_links_title))
        SwitchRow(stringResource(R.string.privacy_strip_links), stringResource(R.string.privacy_strip_links_text), prefs.stripTracking, onStrip)
    }
}

// ---- Storage

@Composable
fun StorageRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val use by model.storage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.measureStorage() }
    StoragePage(use, onBack, model::clearAttachments, modifier)
}

@Composable
internal fun StoragePage(use: StorageUse?, onBack: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    SettingsScaffold(stringResource(R.string.storage_title), onBack, modifier) {
        if (use == null) {
            Text(stringResource(R.string.storage_measuring))
        } else {
            StorageLine(stringResource(R.string.storage_database), size(use.database))
            StorageLine(stringResource(R.string.storage_sources), size(use.sources))
            StorageLine(stringResource(R.string.storage_attachments), size(use.attachments))
            Text(
                stringResource(R.string.storage_clear_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClear, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = use.attachments > 0) {
                Text(stringResource(R.string.storage_clear))
            }
        }
    }
}

@Composable
private fun StorageLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}
