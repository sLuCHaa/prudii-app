package com.prudii.mail.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.PrudiiIcons

private class Look(
    val icon: Int,
    val title: String,
    val text: String?,
    val container: Color,
    val iconColor: Color,
    val buttonColor: Color,
    /** From left to right. */
    val buttons: List<Pair<String, () -> Unit>> = emptyList(),
    /** The colour of the writing, if it is not the usual one. */
    val ink: Color? = null,
)

@Composable
internal fun InboxBanner(banner: Banner, model: InboxViewModel, time: MailTime) {
    val look = banner.look(model, time)
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        color = look.container,
        contentColor = look.ink ?: MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 4.dp)) {
            Row(
                Modifier.semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
                Arrangement.spacedBy(12.dp),
            ) {
                Icon(painterResource(look.icon), null, Modifier.size(24.dp), look.iconColor)
                Column(Modifier.weight(1f)) {
                    Text(look.title, style = MaterialTheme.typography.labelLarge)
                    if (look.text != null) {
                        Text(
                            look.text,
                            color = look.ink?.copy(alpha = .85f) ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (look.buttons.isEmpty()) Spacer(Modifier.height(10.dp))
            FlowRow(Modifier.fillMaxWidth(), Arrangement.End) {
                for ((label, action) in look.buttons) {
                    TextButton(action, colors = ButtonDefaults.textButtonColors(contentColor = look.buttonColor)) {
                        Text(label)
                    }
                }
            }
        }
    }
}

@Composable
private fun Banner.look(model: InboxViewModel, time: MailTime): Look {
    val scheme = MaterialTheme.colorScheme
    val mail = LocalMailColors.current
    return when (this) {
        is Banner.LoginExpired -> Look(
            PrudiiIcons.Warning,
            stringResource(R.string.login_title, name),
            if (since == null) stringResource(R.string.login_text_unknown) else stringResource(R.string.login_text, time.moment(since)),
            scheme.errorContainer, scheme.error, scheme.onSurface,
            listOf(
                stringResource(R.string.later) to { model.dismiss(this) },
                stringResource(R.string.login_again) to { model.signInAgain(accountId) },
            ),
        )
        is Banner.ActionsFailed -> Look(
            PrudiiIcons.Warning,
            pluralStringResource(R.plurals.actions_failed, count, count),
            null, scheme.errorContainer, scheme.error, scheme.onSurface,
            listOf(stringResource(R.string.failed_show) to { model.showFailed() }),
        )
        is Banner.OutboxTrouble -> Look(
            PrudiiIcons.Warning,
            pluralStringResource(R.plurals.outbox_trouble, count, count),
            null, scheme.errorContainer, scheme.error, scheme.onSurface,
            listOf(stringResource(R.string.failed_show) to { model.openOutbox() }),
        )
        is Banner.Paused -> Look(
            PrudiiIcons.Paused,
            stringResource(R.string.paused_title),
            stringResource(R.string.paused_text, time.moment(from), time.moment(to)),
            mail.warningContainer, mail.warning, scheme.onSurface,
            listOf(
                stringResource(R.string.paused_hide) to { model.dismiss(this) },
                stringResource(R.string.paused_fix) to { model.fixPause() },
            ),
        )
        is Banner.Update -> Look(
            PrudiiIcons.Download,
            stringResource(R.string.update_banner_title, versionName),
            summary?.let { stringResource(R.string.update_banner_text, it) },
            scheme.primaryContainer, scheme.onPrimaryContainer, scheme.onPrimaryContainer,
            listOf(
                stringResource(R.string.later) to { model.laterUpdate() },
                stringResource(R.string.update_banner_see) to { model.openUpdates() },
            ),
            ink = scheme.onPrimaryContainer,
        )
        Banner.Offline -> Look(
            PrudiiIcons.Offline,
            stringResource(R.string.offline_title),
            stringResource(R.string.offline_text),
            scheme.surfaceVariant, scheme.onSurface, scheme.primary,
            listOf(stringResource(R.string.offline_retry) to { model.fetchAll() }),
        )
    }
}
