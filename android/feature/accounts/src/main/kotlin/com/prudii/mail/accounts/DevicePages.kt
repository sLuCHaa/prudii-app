package com.prudii.mail.accounts

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.sync.SlowReason

/** The settings pages of the system. Each returns false if the page does not exist on this device. */
interface DeviceSettings {
    /** The system dialog for the battery access. */
    fun askForBattery(): Boolean

    /** Samsung's list "Never sleeping apps". */
    fun openSleepSettings(): Boolean

    fun openNotificationSettings(): Boolean
}

/** For previews and tests of pages that never open settings. */
internal object NoDeviceSettings : DeviceSettings {
    override fun askForBattery() = false

    override fun openSleepSettings() = false

    override fun openNotificationSettings() = false
}

private val ORDER = listOf(SetupPage.NOTIFICATIONS, SetupPage.BATTERY, SetupPage.SAMSUNG)

internal fun SetupPage.isDevicePage() = this == SetupPage.FETCH || this in ORDER

/** The pages after the fetch page that this device needs, in order. */
fun devicePages(device: DeviceUi, mode: SyncMode): List<SetupPage> = buildList {
    if (!device.notificationsAllowed) add(SetupPage.NOTIFICATIONS)
    if (!device.unrestricted && mode != SyncMode.MANUAL) add(SetupPage.BATTERY)
    if (device.samsung && !device.samsungDone) add(SetupPage.SAMSUNG)
}

/** The page after [after], or null if the setup is over. Looks at the device as it is now. */
fun nextDevicePage(after: SetupPage, device: DeviceUi, mode: SyncMode): SetupPage? {
    val seen = ORDER.indexOf(after)
    return devicePages(device, mode).firstOrNull { ORDER.indexOf(it) > seen }
}

@Composable
private fun DeviceNoteText(note: DeviceNote?, missing: Int) {
    when (note) {
        DeviceNote.SETTINGS_MISSING -> Hint(stringResource(missing))
        DeviceNote.IMAP_FAILED -> Hint(stringResource(R.string.imap_failed))
        null -> Unit
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text,
        Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
}

/** Step 3: how often to fetch this account. */
@Composable
internal fun FetchPage(state: SetupState, model: SetupViewModel, onBack: () -> Unit) {
    val account by model.account.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val kind = account?.kind ?: state.form.kind
    val mode = state.mode ?: account?.mode?.takeIf { it.fitsKind(kind) } ?: suggestedMode(kind)
    val title = account?.title?.let { stringResource(R.string.fetch_bar, it) } ?: stringResource(R.string.fetch_bar_plain)
    SetupScaffold(
        title = title,
        step = SetupPage.FETCH.step(),
        onBack = onBack,
        foot = {
            Button({ model.next() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.next))
            }
        },
    ) {
        Title(stringResource(R.string.fetch_title))
        FetchChoice(kind, mode, account?.minutesNow, account?.slower, onMode = model::setMode)
        if (kind == AccountKind.OUTLOOK && account?.slower == SlowReason.NO_IDLE) {
            OutlinedButton(
                { activity?.let(model::askForImap) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.fetch_ask_imap)) }
        }
        DeviceNoteText(state.deviceNote, R.string.settings_missing_battery)
        Hint(stringResource(R.string.fetch_all_hint))
    }
}

@Composable
internal fun NotificationsPage(
    state: SetupState,
    model: SetupViewModel,
    settings: DeviceSettings,
    onAsk: () -> Unit,
) {
    SetupScaffold(
        title = null,
        step = null,
        onBack = { model.skip() },
        foot = {
            if (state.notificationsBlocked) {
                Button(
                    { model.settingsOpened(settings.openNotificationSettings()) },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.settings_open)) }
            } else {
                Button(onAsk, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notifications_allow))
                }
            }
            TextButton({ model.skip() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.not_now))
            }
        },
    ) {
        Title(stringResource(R.string.notifications_title))
        Text(stringResource(R.string.notifications_text), style = MaterialTheme.typography.bodyLarge)
        if (state.notificationsBlocked) Hint(stringResource(R.string.notifications_blocked))
        DeviceNoteText(state.deviceNote, R.string.settings_missing_notifications)
    }
}

@Composable
internal fun BatteryPage(state: SetupState, model: SetupViewModel, settings: DeviceSettings) {
    SetupScaffold(
        title = null,
        step = null,
        onBack = { model.skip() },
        foot = {
            Button(
                { model.settingsOpened(settings.askForBattery()) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.battery_allow)) }
            TextButton({ model.skip() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.not_now))
            }
        },
    ) {
        Title(stringResource(R.string.battery_title))
        Text(stringResource(R.string.battery_text), style = MaterialTheme.typography.bodyLarge)
        Compare(stringResource(R.string.battery_with), stringResource(R.string.battery_with_text), true)
        Compare(stringResource(R.string.battery_without), stringResource(R.string.battery_without_text), false)
        DeviceNoteText(state.deviceNote, R.string.settings_missing_battery)
    }
}

@Composable
private fun Compare(title: String, text: String, good: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (good) colors.primaryContainer else colors.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun SamsungPage(state: SetupState, model: SetupViewModel, settings: DeviceSettings) {
    SetupScaffold(
        title = stringResource(R.string.samsung_bar),
        step = null,
        onBack = { model.skip() },
        foot = {
            Text(stringResource(R.string.samsung_ask), style = MaterialTheme.typography.titleSmall)
            Button({ model.samsungDone() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.samsung_done))
            }
            TextButton({ model.skip() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.samsung_later))
            }
        },
    ) {
        Title(stringResource(R.string.samsung_title))
        Text(stringResource(R.string.samsung_text), style = MaterialTheme.typography.bodyLarge)
        Numbered(1) {
            TextButton(
                { model.settingsOpened(settings.openSleepSettings()) },
                Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.settings_open)) }
            Hint(stringResource(R.string.samsung_1_hint))
        }
        Numbered(2) {
            Text(stringResource(R.string.samsung_2), style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.samsung_2_hint))
        }
        Numbered(3) {
            Text(stringResource(R.string.samsung_3), style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.samsung_3_hint))
        }
        DeviceNoteText(state.deviceNote, R.string.settings_missing_samsung)
        Hint(stringResource(R.string.samsung_missing_hint))
    }
}

@Composable
private fun Numbered(number: Int, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(32.dp)) {
            Box(contentAlignment = Alignment.Center) { Text(number.toString(), style = MaterialTheme.typography.titleSmall) }
        }
        Column(Modifier.weight(1f)) { content() }
    }
}
