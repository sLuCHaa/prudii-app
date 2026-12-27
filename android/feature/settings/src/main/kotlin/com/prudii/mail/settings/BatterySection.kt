package com.prudii.mail.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.Segments

/**
 * The card "Fetching and battery": what the background fetch brings, how often it looks again, what coming back to the app does and
 * the power saving mode. Every choice reports the whole [BatteryChoices] with one value changed.
 */
@Composable
internal fun ColumnScope.BatterySection(choices: BatteryChoices, onChange: (BatteryChoices) -> Unit) {
    SectionLabel(stringResource(R.string.battery_title))
    RowCard {
        block { Hint(stringResource(R.string.battery_intro)) }
        block {
            val title = stringResource(R.string.battery_folders)
            Label(title, null)
            Segments(
                listOf(
                    false to stringResource(R.string.battery_folders_all),
                    true to stringResource(R.string.battery_folders_core),
                ),
                choices.coreFoldersOnly, title,
            ) { onChange(choices.copy(coreFoldersOnly = it)) }
            Hint(stringResource(if (choices.coreFoldersOnly) R.string.battery_folders_core_hint else R.string.battery_folders_all_hint))
        }
        unfold(open = choices.coreFoldersOnly) {
            block {
                val title = stringResource(R.string.battery_rest)
                Label(title, null)
                Segments(
                    listOf(3, 6, 12, 24).map { it to stringResource(R.string.battery_hours, it) },
                    choices.restHours, title,
                ) { onChange(choices.copy(restHours = it)) }
                Hint(stringResource(R.string.battery_rest_hint))
            }
        }
        block {
            val title = stringResource(R.string.battery_extra)
            Label(title, null)
            Segments(
                listOf(15, 30, 60).map { it to stringResource(R.string.battery_minutes, it) },
                choices.extraMinutes, title,
            ) { onChange(choices.copy(extraMinutes = it)) }
            Hint(stringResource(R.string.battery_extra_hint))
        }
        block {
            val title = stringResource(R.string.battery_return)
            Label(title, null)
            Segments(
                listOf(
                    0 to stringResource(R.string.battery_return_always),
                    1 to stringResource(R.string.battery_return_1),
                    5 to stringResource(R.string.battery_return_5),
                ),
                choices.returnMinutes, title,
            ) { onChange(choices.copy(returnMinutes = it)) }
            Hint(
                stringResource(
                    when (choices.returnMinutes) {
                        1 -> R.string.battery_return_1_hint
                        5 -> R.string.battery_return_5_hint
                        else -> R.string.battery_return_always_hint
                    },
                ),
            )
        }
        switchRow(
            stringResource(R.string.battery_saver), stringResource(R.string.battery_saver_text), choices.slowerInPowerSave,
            icon = PrudiiIcons.Battery,
        ) { onChange(choices.copy(slowerInPowerSave = it)) }
    }
}
