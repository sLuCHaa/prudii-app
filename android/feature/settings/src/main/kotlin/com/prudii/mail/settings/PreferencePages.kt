package com.prudii.mail.settings

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.prudii.mail.ui.colors
import androidx.compose.foundation.layout.ColumnScope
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
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize

/** One choice out of several, each row at least 48 dp high; the group is one unit for TalkBack. */
@Composable
internal fun <T> ChoiceGroup(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    leading: (@Composable (T) -> Unit)? = null,
) {
    SectionTitle(title)
    Column(Modifier.selectableGroup()) {
        for ((value, label) in options) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected == value, role = Role.RadioButton, onClick = { onSelect(value) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected == value, onClick = null)
                leading?.invoke(value)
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
    DisplayPage(
        prefs, onBack, model::setDarkMode, model::setAccent, model::setDensity, model::setClock,
        model::openLanguageSettings, modifier,
    )
}

/**
 * Dark mode, accent colour, row height, time format and language. "From the wallpaper" is offered only where Android
 * has it; safety colours never follow the accent.
 */
@Composable
internal fun DisplayPage(
    prefs: Preferences,
    onBack: () -> Unit,
    onDarkMode: (DarkMode) -> Unit,
    onAccent: (Accent) -> Unit,
    onDensity: (Density) -> Unit = {},
    onClock: (ClockMode) -> Unit = {},
    onLanguage: () -> Unit = {},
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
        val accents = Accent.entries.filter { it != Accent.SYSTEM || prefs.dynamicAvailable }
        ChoiceGroup(
            stringResource(R.string.display_palette),
            accents.map { it to stringResource(accentName(it)) },
            prefs.accent, onAccent,
            leading = { accent -> AccentDot(accent) },
        )
        Text(
            stringResource(R.string.display_green_note), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceGroup(
            stringResource(R.string.display_density),
            listOf(
                Density.COMPACT to stringResource(R.string.display_density_compact),
                Density.MEDIUM to stringResource(R.string.display_density_medium),
                Density.SPACIOUS to stringResource(R.string.display_density_spacious),
            ),
            prefs.density, onDensity,
        )
        ChoiceGroup(
            stringResource(R.string.display_clock),
            listOf(
                ClockMode.SYSTEM to stringResource(R.string.display_clock_system),
                ClockMode.H12 to stringResource(R.string.display_clock_12),
                ClockMode.H24 to stringResource(R.string.display_clock_24),
            ),
            prefs.clock, onClock,
        )
        if (prefs.languageAvailable) {
            PageRow(stringResource(R.string.display_language), stringResource(R.string.display_language_text)) { onLanguage() }
        }
    }
}

private fun accentName(accent: Accent): Int = when (accent) {
    Accent.TERRACOTTA -> R.string.display_palette_terracotta
    Accent.BLUE -> R.string.display_accent_blue
    Accent.PURPLE -> R.string.display_accent_purple
    Accent.GREEN -> R.string.display_accent_green
    Accent.TEAL -> R.string.display_accent_teal
    Accent.ORANGE -> R.string.display_accent_orange
    Accent.PINK -> R.string.display_accent_pink
    Accent.RED -> R.string.display_accent_red
    Accent.AMBER -> R.string.display_accent_amber
    Accent.SYSTEM -> R.string.display_palette_system
}

/** The colour of the accent as the theme shows it; the wallpaper has none of its own. */
@Composable
private fun AccentDot(accent: Accent) {
    val color = accent.colors(isSystemInDarkTheme())?.primary ?: MaterialTheme.colorScheme.outline
    Box(Modifier.padding(start = 12.dp).size(20.dp).background(color, CircleShape))
}

// ---- Swiping

@Composable
fun SwipeRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    SwipePage(prefs, onBack, model::setSwipe, modifier)
}

@Composable
internal fun SwipePage(prefs: Preferences, onBack: () -> Unit, onSwipe: (right: Boolean, SwipeAction) -> Unit, modifier: Modifier = Modifier) {
    SettingsScaffold(stringResource(R.string.swipe_title), onBack, modifier) { SwipeContent(prefs, onSwipe) }
}

@Composable
private fun SwipeContent(prefs: Preferences, onSwipe: (right: Boolean, SwipeAction) -> Unit) {
    val options = listOf(
        SwipeAction.ARCHIVE to stringResource(R.string.swipe_archive),
        SwipeAction.DELETE to stringResource(R.string.swipe_delete),
        SwipeAction.MARK_READ to stringResource(R.string.swipe_read),
        SwipeAction.NOTHING to stringResource(R.string.swipe_nothing),
    )
    ChoiceGroup(stringResource(R.string.swipe_right), options, prefs.swipeRight, onSelect = { onSwipe(true, it) })
    ChoiceGroup(stringResource(R.string.swipe_left), options, prefs.swipeLeft, onSelect = { onSwipe(false, it) })
}

// ---- Inbox

@Composable
fun InboxRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    InboxPage(
        prefs, onBack, model::setSwipe, model::setHideStarred, model::setCountAllFolders,
        model::setCountCleanup, model::setCountStarred, model::setMailSort, modifier,
    )
}

/** Swiping, starred mails, the counts in the folder list and the order of the lists. */
@Composable
internal fun InboxPage(
    prefs: Preferences,
    onBack: () -> Unit,
    onSwipe: (right: Boolean, SwipeAction) -> Unit,
    onHideStarred: (Boolean) -> Unit,
    onCountAll: (Boolean) -> Unit,
    onCountCleanup: (Boolean) -> Unit,
    onCountStarred: (Boolean) -> Unit,
    onSort: (MailSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(stringResource(R.string.inbox_title), onBack, modifier) {
        SwipeContent(prefs, onSwipe)
        SwitchRow(stringResource(R.string.display_hide_starred), stringResource(R.string.display_hide_starred_text), prefs.hideStarred, onHideStarred)
        SectionTitle(stringResource(R.string.inbox_counts_title))
        SwitchRow(stringResource(R.string.inbox_count_all), stringResource(R.string.inbox_count_all_text), prefs.countAllFolders, onCountAll)
        SwitchRow(stringResource(R.string.inbox_count_cleanup), stringResource(R.string.inbox_count_cleanup_text), prefs.countCleanup, onCountCleanup)
        SwitchRow(stringResource(R.string.inbox_count_starred), stringResource(R.string.inbox_count_starred_text), prefs.countStarred, onCountStarred)
        ChoiceGroup(
            stringResource(R.string.inbox_sort_title),
            listOf(
                MailSort.DATE_DESC to stringResource(R.string.sort_date_desc),
                MailSort.DATE_ASC to stringResource(R.string.sort_date_asc),
                MailSort.SENDER_ASC to stringResource(R.string.sort_sender_asc),
                MailSort.SENDER_DESC to stringResource(R.string.sort_sender_desc),
                MailSort.SUBJECT_ASC to stringResource(R.string.sort_subject_asc),
                MailSort.SUBJECT_DESC to stringResource(R.string.sort_subject_desc),
            ),
            prefs.mailSort, onSort,
        )
    }
}

// ---- Privacy

@Composable
fun PrivacyRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    PrivacyPage(
        prefs, state?.accounts.orEmpty(), onBack, model::setRemoteImages, model::setStripTracking, modifier,
        stringResource(R.string.page_reading), model::setMailTextSize,
    )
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
    title: String = stringResource(R.string.privacy_title),
    onTextSize: (MailTextSize) -> Unit = {},
) {
    SettingsScaffold(title, onBack, modifier) {
        ChoiceGroup(
            stringResource(R.string.reading_text_size),
            MailTextSize.entries.map { it to stringResource(R.string.reading_text_size_percent, it.percent) },
            prefs.mailTextSize, onTextSize,
        )
        Text(
            stringResource(R.string.reading_text_size_text), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
fun StorageRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier, onOpenImport: () -> Unit = {}) {
    val use by model.storage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.measureStorage() }
    StoragePage(
        use, onBack, model::clearAttachments, modifier, stringResource(R.string.page_storage),
        if (model.importAvailable) {
            { PageRow(stringResource(R.string.import_title), stringResource(R.string.settings_import_text)) { onOpenImport() } }
        } else {
            {}
        },
    )
}

@Composable
internal fun StoragePage(
    use: StorageUse?,
    onBack: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.storage_title),
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    SettingsScaffold(title, onBack, modifier) {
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
        extra()
    }
}

@Composable
private fun StorageLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}
