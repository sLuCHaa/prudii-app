package com.prudii.mail.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.AccountKind

/** Servers can be changed unless the sign-in runs over Google or Microsoft. */
internal fun AccountUi.hasServerSettings() = when (kind) {
    AccountKind.OUTLOOK -> false
    AccountKind.GMAIL -> appPassword
    else -> true
}

@Composable
internal fun AccountDetail(
    state: AccountsState,
    account: AccountUi?,
    model: AccountsViewModel,
    wide: Boolean,
    onBack: () -> Unit,
    modifier: Modifier,
    onNotifications: (() -> Unit)? = null,
) {
    // The account may be gone for one frame before the model has gone back to the list.
    if (account == null) return
    when (state.page) {
        AccountsPage.FETCH -> FetchSubPage(account, model, modifier, onBack)
        AccountsPage.POP3_RULE -> RulePage(account, state, model, modifier, onBack)
        AccountsPage.SIGN_AGAIN -> SignInAgainPage(account, state, model, modifier, onBack)
        AccountsPage.SERVERS -> ServerSettingsPage(account, state, model, modifier, onBack)
        AccountsPage.SIGNATURE -> SignaturePage(account, state, model, modifier, onBack)
        else -> AccountPage(account, state, model, wide, onBack, modifier, onNotifications)
    }
}

@Composable
private fun FetchSubPage(account: AccountUi, model: AccountsViewModel, modifier: Modifier, onBack: () -> Unit) {
    SetupScaffold(
        title = stringResource(R.string.fetch_bar, account.title), step = null, onBack = onBack, modifier = modifier,
    ) {
        FetchChoice(
            account.kind, account.mode, account.minutesNow, account.slower,
            wifiOnly = account.wifiOnly, onWifiOnly = model::setWifiOnly, onMode = model::setMode,
        )
    }
}

@Composable
private fun RulePage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: () -> Unit) {
    SetupScaffold(
        title = stringResource(R.string.pop3_rule_title), step = null, onBack = onBack, modifier = modifier,
        foot = {
            Button({ model.saveRule() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.account_save))
            }
        },
    ) {
        Pop3RulePane(
            rule = state.rule, onChange = model::setRule, saved = account.pop3Rule,
            daysText = state.daysText, onDaysText = model::setDays,
        )
    }
}

@Composable
private fun AccountPage(
    account: AccountUi,
    state: AccountsState,
    model: AccountsViewModel,
    wide: Boolean,
    onBack: () -> Unit,
    modifier: Modifier,
    onNotifications: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    SetupScaffold(
        title = account.title, step = null, onBack = onBack, modifier = modifier, wide = false,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ColorDot(account.color, 44.dp)
            Column {
                Text(account.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    "${account.address} · ${account.kind.label()}", style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        if (account.needsLogin) {
            Problem(stringResource(R.string.account_needs_login))
            Button({ model.openSignAgain() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sign_again_button))
            }
        } else if (account.failing) {
            Problem(stringResource(R.string.account_failing))
            Button({ model.fetchNow() }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !account.fetching) {
                Text(stringResource(R.string.account_try_now))
            }
        }
        if (wide) {
            // The fetch is the most common change: it stands open.
            Text(
                stringResource(R.string.account_fetch), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            FetchChoice(
            account.kind, account.mode, account.minutesNow, account.slower,
            wifiOnly = account.wifiOnly, onWifiOnly = model::setWifiOnly, onMode = model::setMode,
        )
        } else {
            NavRow(stringResource(R.string.account_fetch), paceText(account)) { model.openFetch() }
        }
        OutlinedButton({ model.fetchNow() }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !account.fetching) {
            Text(stringResource(if (account.fetching) R.string.account_fetching else R.string.account_fetch_now))
        }
        OutlinedTextField(
            value = state.name,
            onValueChange = model::setName,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.field_display_name)) },
            placeholder = { Text(account.address) },
            singleLine = true,
        )
        ColorPicker(account.color, onPick = model::setColor, onAuto = model::setColorAuto)
        if (onNotifications != null) {
            NavRow(stringResource(R.string.account_notifications), null, onNotifications)
        }
        NavRow(stringResource(R.string.signature_title), stringResource(R.string.signature_row_text)) { model.openSignature() }
        if (account.kind == AccountKind.POP3) {
            NavRow(stringResource(R.string.pop3_rule_title), null) { model.openRule() }
        }
        if (account.hasServerSettings()) {
            NavRow(stringResource(R.string.account_servers), serversRowText(account)) { model.openServers() }
        }
        OutlinedButton(
            { model.askRemove() }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
        ) { Text(stringResource(R.string.account_remove)) }
    }
}

@Composable
private fun Problem(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(12.dp), color = colors.onErrorContainer, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun NavRow(title: String, text: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (text != null) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun RemoveDialog(ask: RemoveAsk, model: AccountsViewModel) {
    AlertDialog(
        onDismissRequest = model::cancelRemove,
        title = { Text(stringResource(R.string.remove_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.title, fontWeight = FontWeight.Bold)
                Text(stringResource(if (ask.kind == AccountKind.POP3) R.string.remove_text_pop3 else R.string.remove_text))
                if (ask.waiting > 0) {
                    Text(pluralStringResource(R.plurals.remove_waiting, ask.waiting, ask.waiting))
                }
                if (ask.unsent > 0) {
                    Text(pluralStringResource(R.plurals.remove_unsent, ask.unsent, ask.unsent))
                } else if (ask.unsent == RemoveAsk.UNKNOWN) {
                    Text(stringResource(R.string.remove_unsent_unknown))
                }
            }
        },
        confirmButton = {
            TextButton({ model.confirmRemove() }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.remove_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton({ model.cancelRemove() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
