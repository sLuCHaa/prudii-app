package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.ui.PrudiiIcons

private enum class Progress { DONE, ACTIVE, PENDING }

/** Four lines, one after the other. Cancelling works until the account is saved. */
@Composable
internal fun CheckPage(state: SetupState, onCancel: () -> Unit) {
    val form = state.form
    val current = (state.step ?: SetupStep.FIND_SERVER).ordinal
    val signIn = when {
        form.browser -> R.string.check_signin_box
        form.kind == AccountKind.POP3 -> R.string.check_signin_pop3
        else -> R.string.check_signin_imap
    }
    val rows = listOf(
        Triple(R.string.check_find, R.string.check_find_done, form.host.trim().ifEmpty { null }),
        Triple(signIn, R.string.check_signin_done, null),
        Triple(R.string.check_save, R.string.check_save_done, null),
        Triple(R.string.check_fetch, R.string.check_fetch_done, null),
    )
    SetupScaffold(
        title = form.preset?.takeUnless { form.manual }?.name ?: stringResource(R.string.provider_manual),
        step = SetupPage.CHECK.step(),
        onBack = null,
        foot = {
            if (current <= SetupStep.SIGN_IN.ordinal) {
                OutlinedButton(onCancel, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
    ) {
        Text(stringResource(R.string.check_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.check_text), style = MaterialTheme.typography.bodyLarge)
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEachIndexed { index, (working, done, detail) ->
                val progress = when {
                    index < current -> Progress.DONE
                    index == current -> Progress.ACTIVE
                    else -> Progress.PENDING
                }
                CheckRow(progress, if (progress == Progress.DONE) done else working, detail.takeIf { progress == Progress.DONE })
            }
        }
    }
}

@Composable
private fun CheckRow(progress: Progress, label: Int, detail: String?) {
    val name = stringResource(
        when (progress) {
            Progress.DONE -> R.string.step_done
            Progress.ACTIVE -> R.string.step_active
            Progress.PENDING -> R.string.step_pending
        },
    )
    // The line that is working is announced; the others are read in turn.
    val live = if (progress == Progress.ACTIVE) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).then(live)
            .semantics(mergeDescendants = true) { stateDescription = name },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), Alignment.Center) {
            when (progress) {
                Progress.DONE -> Icon(painterResource(PrudiiIcons.AllDone), null, tint = MaterialTheme.colorScheme.primary)
                Progress.ACTIVE -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Progress.PENDING -> Box(
                    Modifier.size(18.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            val text = stringResource(label)
            Text(
                if (progress == Progress.ACTIVE) "$text …" else text,
                color = if (progress == Progress.PENDING) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (detail != null) {
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
