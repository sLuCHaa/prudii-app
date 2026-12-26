package com.prudii.mail.accounts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.sync.SlowReason

/** The three ways to fetch. POP3 has no push, so it has no "instantly". */
enum class FetchOption { INSTANT, INTERVAL, MANUAL }

fun fetchOptions(kind: AccountKind): List<FetchOption> =
    if (kind == AccountKind.POP3) listOf(FetchOption.INTERVAL, FetchOption.MANUAL) else FetchOption.entries

/** What fits the account best: push where the server has it, 5 minutes where it has not. */
fun suggestedMode(kind: AccountKind): SyncMode = if (kind == AccountKind.POP3) SyncMode.EVERY_5 else SyncMode.INSTANT

internal val INTERVALS = listOf(
    SyncMode.EVERY_5 to 5,
    SyncMode.EVERY_15 to 15,
    SyncMode.EVERY_30 to 30,
    SyncMode.EVERY_60 to 60,
)

internal fun SyncMode.option() = when (this) {
    SyncMode.INSTANT -> FetchOption.INSTANT
    SyncMode.MANUAL -> FetchOption.MANUAL
    else -> FetchOption.INTERVAL
}

/** Whether [mode] is a choice [kind] offers at all. */
internal fun SyncMode.fitsKind(kind: AccountKind) = option() in fetchOptions(kind)

/**
 * How often to fetch. [minutesNow] and [slower] are the real pace if it is slower than the choice
 * ([com.prudii.mail.sync.currentMinutes]); both null if nothing is slower.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FetchChoice(
    kind: AccountKind,
    mode: SyncMode,
    minutesNow: Int?,
    slower: SlowReason?,
    modifier: Modifier = Modifier,
    wifiOnly: Boolean? = null,
    onWifiOnly: (Boolean) -> Unit = {},
    onMode: (SyncMode) -> Unit,
) {
    val suggested = suggestedMode(kind)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (minutesNow != null && slower != null) RealPace(kind, minutesNow, slower)
        for (option in fetchOptions(kind)) {
            val selected = mode.option() == option
            val suggestion = when {
                suggested.option() != option -> null
                option == FetchOption.INTERVAL -> pluralStringResource(R.plurals.fetch_suggested_minutes, 5, 5)
                else -> stringResource(R.string.fetch_suggested)
            }
            val (title, text) = when (option) {
                FetchOption.INSTANT -> R.string.fetch_instant to R.string.fetch_instant_text
                FetchOption.INTERVAL -> R.string.fetch_interval to R.string.fetch_interval_text
                FetchOption.MANUAL -> R.string.fetch_manual to R.string.fetch_manual_text
            }
            OptionRow(selected, stringResource(title), listOfNotNull(stringResource(text), suggestion).joinToString(" ")) {
                onMode(
                    when (option) {
                        FetchOption.INSTANT -> SyncMode.INSTANT
                        FetchOption.MANUAL -> SyncMode.MANUAL
                        FetchOption.INTERVAL -> if (selected) mode else SyncMode.EVERY_15
                    },
                )
            }
            if (option == FetchOption.INTERVAL && selected) {
                FlowRow(
                    Modifier.padding(start = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((value, minutes) in INTERVALS) {
                        FilterChip(
                            selected = mode == value,
                            onClick = { onMode(value) },
                            label = { Text(pluralStringResource(R.plurals.fetch_minutes_chip, minutes, minutes)) },
                        )
                    }
                }
            }
        }
        if (wifiOnly != null && mode != SyncMode.MANUAL) WifiOnlyRow(wifiOnly, onWifiOnly)
        if (kind == AccountKind.POP3) Hint(stringResource(R.string.fetch_pop3_note))
    }
}

@Composable
private fun OptionRow(selected: Boolean, title: String, text: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.primaryContainer else colors.surface,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.selectable(selected, onClick = onClick, role = Role.RadioButton)
                .heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected, onClick = null, modifier = Modifier.padding(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** What really happens now, if it is slower than what was chosen. */
@Composable
private fun RealPace(kind: AccountKind, minutes: Int, reason: SlowReason) {
    var how by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            pluralStringResource(R.plurals.fetch_now, minutes, minutes),
            style = MaterialTheme.typography.titleSmall,
        )
        val why = when {
            reason == SlowReason.NEEDS_BATTERY_ACCESS -> R.string.fetch_reason_battery
            reason == SlowReason.POP3_HAS_NO_INSTANT -> R.string.fetch_reason_pop3
            reason == SlowReason.POWER_SAVE -> R.string.fetch_reason_power_save
            kind == AccountKind.OUTLOOK -> R.string.fetch_reason_outlook
            else -> R.string.fetch_reason_idle
        }
        Hint(stringResource(why))
        if (kind == AccountKind.OUTLOOK && reason == SlowReason.NO_IDLE) {
            TextButton({ how = !how }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.fetch_how)) }
            if (how) Hint(stringResource(R.string.fetch_how_outlook))
        }
    }
}

/** "Wi-Fi only": a skipped fetch waits for Wi-Fi; "Fetch now" and opening a folder still work on mobile data. */
@Composable
private fun WifiOnlyRow(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(on, onValueChange = onChange, role = Role.Switch).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.fetch_wifi_only), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.fetch_wifi_only_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(on, onCheckedChange = null)
    }
}
