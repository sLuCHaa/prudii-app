package com.prudii.mail.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun UpdateRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val host = model.updater ?: return
    val state by host.state.collectAsStateWithLifecycle()
    val daily by host.checkDaily.collectAsStateWithLifecycle()
    val context = LocalContext.current
    UpdatePage(
        state, daily, host.versionName, onBack, modifier,
        onDaily = host::setCheckDaily, onCheck = host::check, onUpdate = host::update,
        onAction = { intent ->
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
            }
            host.settle()
        },
    )
}

/** "Updates": the switch, the version, the buttons and, if it failed, how to get past the Auto Blocker. */
@Composable
internal fun UpdatePage(
    state: UpdateUi,
    daily: Boolean,
    versionName: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDaily: (Boolean) -> Unit = {},
    onCheck: () -> Unit = {},
    onUpdate: () -> Unit = {},
    onAction: (Intent) -> Unit = {},
) {
    SettingsScaffold(stringResource(R.string.update_title), onBack, modifier) {
        SwitchRow(stringResource(R.string.update_daily_title), stringResource(R.string.update_daily_text), daily, onDaily)
        Text(stringResource(R.string.update_version, versionName), style = MaterialTheme.typography.bodyLarge)
        val busy = state is UpdateUi.Checking || state is UpdateUi.Downloading || state is UpdateUi.Installing
        OutlinedButton(onCheck, Modifier.heightIn(min = 48.dp), enabled = !busy) { Text(stringResource(R.string.update_check_now)) }
        Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            when (state) {
                UpdateUi.Idle -> {}
                UpdateUi.Checking -> Text(stringResource(R.string.update_checking))
                UpdateUi.UpToDate -> Text(stringResource(R.string.update_up_to_date))
                is UpdateUi.Available -> {
                    Text(stringResource(R.string.update_available, state.versionName), style = MaterialTheme.typography.titleMedium)
                    if (state.notes.isNotBlank()) Text(state.notes, style = MaterialTheme.typography.bodyMedium)
                    Button(onUpdate, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.update_button)) }
                }
                is UpdateUi.Downloading -> {
                    if (state.total > 0) {
                        val share = (state.done * 100 / state.total).toInt().coerceIn(0, 100)
                        Text(stringResource(R.string.update_downloading, share))
                        LinearProgressIndicator(progress = { share / 100f }, Modifier.fillMaxWidth())
                    } else {
                        Text(stringResource(R.string.update_downloading_unknown))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                UpdateUi.Installing -> Text(stringResource(R.string.update_installing))
                is UpdateUi.Action -> {
                    Text(stringResource(R.string.update_action_text))
                    Button({ onAction(state.intent) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.update_action_button)) }
                }
                is UpdateUi.Blocked -> Text(stringResource(R.string.update_blocked), color = MaterialTheme.colorScheme.error)
                is UpdateUi.Failed -> Text(
                    stringResource(
                        when (state.reason) {
                            UpdateFailure.NETWORK -> R.string.update_failed_network
                            UpdateFailure.SPACE -> R.string.update_failed_space
                            UpdateFailure.INVALID -> R.string.update_failed_invalid
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        // Always there, as help; a Samsung phone that blocked the update gets it in the first place.
        SectionTitle(stringResource(R.string.update_autoblocker_title))
        Text(stringResource(R.string.update_autoblocker_steps), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.update_autoblocker_downside),
            Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
