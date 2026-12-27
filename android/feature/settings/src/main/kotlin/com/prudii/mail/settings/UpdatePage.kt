package com.prudii.mail.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.prudii.mail.ui.DangerButton
import com.prudii.mail.ui.LocalMailColors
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
    val lastCheck by host.lastCheck.collectAsStateWithLifecycle()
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
        lastCheck = lastCheck, onCancel = host::cancel,
    )
}

/**
 * "Updates": the version, large, with where the check stands below it (what is new, the button, the load with its bar), the
 * daily switch and help for the Auto Blocker of a Samsung phone, which is open on its own once the update was stopped.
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
    lastCheck: Long? = null,
    onCancel: () -> Unit = {},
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
            UpdateUi.CheckFailed -> NoteCard(
                NoteKind.BAD, PrudiiIcons.Warning, stringResource(R.string.update_check_failed_title), stringResource(R.string.update_check_failed),
                action = { DangerButton(stringResource(R.string.update_check_again), onCheck, Modifier.fillMaxWidth(), icon = PrudiiIcons.Refresh, solid = true) },
            )
            else -> {}
        }
        if (state is UpdateUi.Blocked || state is UpdateUi.Failed || state == UpdateUi.CheckFailed) Spacer(Modifier.height(12.dp))
        val busy = state is UpdateUi.Checking || state is UpdateUi.Downloading || state is UpdateUi.Installing
        val running = busy || state is UpdateUi.Available || state is UpdateUi.Action
        val checked = lastCheck?.let { checkedText(it) }
        // Idle and a failed check know of no offer, so the last answer was "up to date"; after a stopped update that is not said.
        val showsLast = checked != null && (state == UpdateUi.Idle || state == UpdateUi.CheckFailed)
        RowCard {
            block {
                BigValue(versionName, stringResource(R.string.update_installed))
                // What the check found; read out when it changes.
                Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                    val shows = showsLast || (state != UpdateUi.Idle && state != UpdateUi.CheckFailed && state !is UpdateUi.Blocked && state !is UpdateUi.Failed)
                    if (shows) {
                        HorizontalDivider(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (showsLast) {
                                StatusRow(
                                    PrudiiIcons.Selected, null, stringResource(R.string.update_checked_at, checked.orEmpty()),
                                    stringResource(R.string.update_checked_current),
                                )
                            } else Status(state, checked, onUpdate, onAction, onCancel)
                        }
                    }
                }
                if (!running || state is UpdateUi.Checking) {
                    Spacer(Modifier.height(16.dp))
                    QuietButton(stringResource(R.string.update_check_now), onCheck, icon = PrudiiIcons.Refresh, enabled = !busy)
                }
            }
        }
        if (state is UpdateUi.Downloading || state == UpdateUi.Installing) {
            Spacer(Modifier.height(12.dp))
            RowCard {
                block {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        val mail = LocalMailColors.current
                        Badge(PrudiiIcons.Refresh, mail.signalContainer, mail.signal)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.update_closes_title), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.update_closes_text), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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

/** "Today, 09:12": the system words for the day and the clock the user chose. */
@Composable
private fun checkedText(millis: Long): String {
    val context = LocalContext.current
    return remember(millis, context) {
        DateUtils.getRelativeDateTimeString(context, millis, DateUtils.DAY_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0).toString()
    }
}

/** A round 40 dp ground with an icon, before the title of a status. */
@Composable
private fun Badge(@androidx.annotation.DrawableRes icon: Int, ground: Color, ink: Color) {
    Box(Modifier.size(40.dp).background(ground, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = ink)
    }
}

/** The title of a state of the check with a line below it; [accent]: the icon is the page's own colour, else a quiet one. */
@Composable
private fun StatusRow(@androidx.annotation.DrawableRes icon: Int, accent: Boolean?, title: String, text: String?) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (accent == true) Badge(icon, scheme.primaryContainer, scheme.onPrimaryContainer)
        else Badge(icon, scheme.onSurface.copy(alpha = .06f), scheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** What the notes of a version say, line by line: marks of a list are dropped, at most five lines. */
internal fun noteLines(notes: String): List<String> =
    notes.lines().map { it.trim().trimStart('-', '*', '•', '·').trim() }.filter { it.isNotEmpty() }.take(MAX_NOTE_LINES)

private const val MAX_NOTE_LINES = 5

/** The line or lines of one state of the check. */
@Composable
private fun Status(state: UpdateUi, checked: String?, onUpdate: () -> Unit, onAction: (Intent) -> Unit, onCancel: () -> Unit) {
    val style = MaterialTheme.typography.bodyLarge
    val context = LocalContext.current
    when (state) {
        UpdateUi.Idle, UpdateUi.CheckFailed, is UpdateUi.Blocked, is UpdateUi.Failed -> {}
        UpdateUi.Checking -> {
            Text(stringResource(R.string.update_checking), style = style)
            ProgressLine(null)
        }
        UpdateUi.UpToDate -> StatusRow(
            PrudiiIcons.Selected, null, stringResource(R.string.update_up_to_date), checked?.let { stringResource(R.string.update_checked_at, it) },
        )
        is UpdateUi.Available -> {
            StatusRow(
                PrudiiIcons.Download, true, stringResource(R.string.update_available, state.versionName),
                checked?.let { stringResource(R.string.update_checked_at, it) },
            )
            val lines = noteLines(state.notes)
            if (lines.isNotEmpty()) {
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.update_whats_new), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for (line in lines) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.padding(top = 9.dp).size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                            Text(line, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            val label = state.size?.takeIf { it > 0 }?.let { stringResource(R.string.update_button_size, Formatter.formatShortFileSize(context, it)) }
            MainButton(label ?: stringResource(R.string.update_button), onUpdate, Modifier.padding(top = 4.dp), icon = PrudiiIcons.Download)
        }
        is UpdateUi.Downloading -> {
            val known = state.total > 0
            StatusRow(
                PrudiiIcons.Download, true,
                if (state.versionName.isNotBlank()) stringResource(R.string.update_downloading_title, state.versionName) else stringResource(R.string.update_downloading_unknown),
                if (known) stringResource(
                    R.string.update_downloaded_of, Formatter.formatShortFileSize(context, state.done), Formatter.formatShortFileSize(context, state.total),
                ) else null,
            )
            if (known) {
                val share = (state.done * 100 / state.total).toInt().coerceIn(0, 100)
                ProgressLine(share / 100f)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(stringResource(R.string.update_percent, share), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CancelButton(onCancel)
                }
            } else {
                ProgressLine(null)
                Row(Modifier.fillMaxWidth(), Arrangement.End) { CancelButton(onCancel) }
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

@Composable
private fun CancelButton(onCancel: () -> Unit) {
    TextButton(onCancel, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.update_cancel), style = MaterialTheme.typography.labelLarge) }
}
