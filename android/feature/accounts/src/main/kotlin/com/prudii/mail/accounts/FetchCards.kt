package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.Option
import com.prudii.mail.ui.OptionList
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.Segments
import com.prudii.mail.ui.Unfold

/**
 * How often to fetch, as cards of a settings page: the three ways, the steps of "at intervals" unfolding below it, "Wi-Fi only"
 * (not with "by hand") and for POP3 the note. [minutesNow] and [slower] are the real pace if it is slower than the choice.
 * The setup keeps [FetchChoice].
 */
@Composable
internal fun FetchCards(
    kind: AccountKind,
    mode: SyncMode,
    minutesNow: Int?,
    slower: SlowReason?,
    wifiOnly: Boolean?,
    onWifiOnly: (Boolean) -> Unit,
    onMode: (SyncMode) -> Unit,
) {
    val suggested = suggestedMode(kind)
    val chosen = mode.option()
    Column {
        if (minutesNow != null && slower != null) {
            RealPaceNote(kind, minutesNow, slower)
            Spacer(Modifier.height(12.dp))
        }
        val options = fetchOptions(kind).map { option ->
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
            Option(option, stringResource(title), listOfNotNull(stringResource(text), suggestion).joinToString(" "))
        }
        RowCard {
            OptionList(options, chosen) { option ->
                onMode(
                    when (option) {
                        FetchOption.INSTANT -> SyncMode.INSTANT
                        FetchOption.MANUAL -> SyncMode.MANUAL
                        FetchOption.INTERVAL -> if (chosen == FetchOption.INTERVAL) mode else SyncMode.EVERY_15
                    },
                )
            }
            unfold(chosen == FetchOption.INTERVAL) {
                block {
                    Segments(
                        INTERVALS.map { (value, minutes) -> value to pluralStringResource(R.plurals.fetch_minutes_chip, minutes, minutes) },
                        selected = mode, label = stringResource(R.string.fetch_interval), onSelect = onMode,
                    )
                }
            }
        }
        if (wifiOnly != null && mode != SyncMode.MANUAL) {
            Spacer(Modifier.height(12.dp))
            RowCard {
                switchRow(
                    stringResource(R.string.fetch_wifi_only), stringResource(R.string.fetch_wifi_only_text), wifiOnly,
                    icon = PrudiiIcons.Wifi, onChange = onWifiOnly,
                )
            }
        }
        if (kind == AccountKind.POP3) {
            Spacer(Modifier.height(12.dp))
            NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Timer, null, stringResource(R.string.fetch_pop3_note))
        }
    }
}

/** What really happens now, if it is slower than what was chosen. */
@Composable
private fun RealPaceNote(kind: AccountKind, minutes: Int, reason: SlowReason) {
    var how by rememberSaveable { mutableStateOf(false) }
    val why = when {
        reason == SlowReason.NEEDS_BATTERY_ACCESS -> R.string.fetch_reason_battery
        reason == SlowReason.POP3_HAS_NO_INSTANT -> R.string.fetch_reason_pop3
        reason == SlowReason.POWER_SAVE -> R.string.fetch_reason_power_save
        kind == AccountKind.OUTLOOK -> R.string.fetch_reason_outlook
        else -> R.string.fetch_reason_idle
    }
    val help = kind == AccountKind.OUTLOOK && reason == SlowReason.NO_IDLE
    NoteCard(
        NoteKind.NEUTRAL, PrudiiIcons.Timer, pluralStringResource(R.plurals.fetch_now, minutes, minutes), stringResource(why),
        action = if (help) ({
            Column {
                TextButton({ how = !how }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.fetch_how)) }
                Unfold(how) { Text(stringResource(R.string.fetch_how_outlook)) }
            }
        }) else null,
    )
}
