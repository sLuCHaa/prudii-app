package com.prudii.mail.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.UnfoldCaret

@Composable
internal fun UpdateRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val host = model.updater ?: return
    val state by host.state.collectAsStateWithLifecycle()
    val daily by host.checkDaily.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Back on the page, also from the system dialog: an offer is kept, or shown (see UpdateHost.settle).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { host.settle() }
    UpdatePage(
        state, daily, host.versionName, onBack, modifier,
        onDaily = host::setCheckDaily, onCheck = host::check, onUpdate = host::update,
        onAction = { intent ->
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
            }
        },
    )
}

/**
 * "Updates": the version, large, with where the check stands below it, the daily switch and help for the Auto Blocker of a
 * Samsung phone, which is open on its own once the update was stopped.
 */
@Composable
internal fun UpdatePage(
    state: UpdateUi,
    daily: Boolean,
    versionName: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onDaily: (Boolean) -> Unit = {},
    onCheck: () -> Unit = {},
    onUpdate: () -> Unit = {},
    onAction: (Intent) -> Unit = {},
) {
    SettingsPane(stringResource(R.string.update_title), onBack, stringResource(R.string.settings_back), modifier) {
        when (state) {
            is UpdateUi.Blocked -> NoteCard(NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.update_blocked))
            is UpdateUi.Failed -> NoteCard(
                NoteKind.BAD, PrudiiIcons.Warning, null,
                stringResource(
                    when (state.reason) {
                        UpdateFailure.NETWORK -> R.string.update_failed_network
                        UpdateFailure.SPACE -> R.string.update_failed_space
                        UpdateFailure.INVALID -> R.string.update_failed_invalid
                        UpdateFailure.CERTIFICATE -> R.string.update_failed_certificate
                    },
                ),
            )
            UpdateUi.CheckFailed -> NoteCard(NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.update_check_failed))
            else -> {}
        }
        if (state is UpdateUi.Blocked || state is UpdateUi.Failed || state == UpdateUi.CheckFailed) Spacer(Modifier.height(12.dp))
        val busy = state is UpdateUi.Checking || state is UpdateUi.Downloading || state is UpdateUi.Installing
        val running = busy || state is UpdateUi.Available || state is UpdateUi.Action
        RowCard {
            block {
                BigValue(versionName, stringResource(R.string.update_installed))
                // What the check found; read out when it changes.
                Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                    if (state != UpdateUi.Idle && state != UpdateUi.CheckFailed && state !is UpdateUi.Blocked && state !is UpdateUi.Failed) {
                        HorizontalDivider(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Status(state, onUpdate, onAction) }
                    }
                }
                if (!running || state is UpdateUi.Checking) {
                    Spacer(Modifier.height(16.dp))
                    QuietButton(stringResource(R.string.update_check_now), onCheck, icon = PrudiiIcons.Refresh, enabled = !busy)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        RowCard {
            switchRow(stringResource(R.string.update_daily_title), stringResource(R.string.update_daily_text), daily, onChange = onDaily)
        }
        Spacer(Modifier.height(12.dp))
        var helpOpen by rememberSaveable { mutableStateOf(false) }
        val open = helpOpen || state is UpdateUi.Blocked
        RowCard {
            row(
                stringResource(R.string.update_autoblocker_title), icon = PrudiiIcons.Protected,
                modifier = Modifier.semantics { if (open) collapse { helpOpen = false; true } else expand { helpOpen = true; true } },
                trailing = { UnfoldCaret(open) },
            ) { helpOpen = !open }
            unfold(open) {
                block {
                    Text(stringResource(R.string.update_autoblocker_steps), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.update_autoblocker_downside), Modifier.padding(top = 10.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The line or lines of one state of the check. */
@Composable
private fun Status(state: UpdateUi, onUpdate: () -> Unit, onAction: (Intent) -> Unit) {
    val style = MaterialTheme.typography.bodyLarge
    when (state) {
        UpdateUi.Idle, UpdateUi.CheckFailed, is UpdateUi.Blocked, is UpdateUi.Failed -> {}
        UpdateUi.Checking -> Text(stringResource(R.string.update_checking), style = style)
        UpdateUi.UpToDate -> Text(stringResource(R.string.update_up_to_date), style = style)
        is UpdateUi.Available -> {
            Text(stringResource(R.string.update_available, state.versionName), style = MaterialTheme.typography.titleSmall)
            if (state.notes.isNotBlank()) Text(state.notes, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MainButton(stringResource(R.string.update_button), onUpdate, Modifier.padding(top = 4.dp), icon = PrudiiIcons.Download)
        }
        is UpdateUi.Downloading -> {
            if (state.total > 0) {
                val share = (state.done * 100 / state.total).toInt().coerceIn(0, 100)
                Text(stringResource(R.string.update_downloading, share), style = style)
                ProgressLine(share / 100f)
            } else {
                Text(stringResource(R.string.update_downloading_unknown), style = style)
                ProgressLine(null)
            }
        }
        UpdateUi.Installing -> {
            Text(stringResource(R.string.update_installing), style = style)
            ProgressLine(null)
        }
        is UpdateUi.Action -> {
            Text(stringResource(R.string.update_action_text), style = style)
            MainButton(stringResource(R.string.update_action_button), { onAction(state.intent) }, Modifier.padding(top = 4.dp))
        }
    }
}
