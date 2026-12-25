package com.prudii.mail.accounts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPresets

/** The sub-text of the servers row on the account page: what is missing, or the incoming server. */
@Composable
internal fun serversRowText(account: AccountUi): String =
    if (account.smtp == null) stringResource(R.string.servers_no_smtp) else account.incoming.host

/** "Server settings": incoming and outgoing server of a password account; checked before anything is saved. */
@Composable
internal fun ServerSettingsPage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: () -> Unit) {
    val form = state.servers ?: return
    val errors = state.errors
    val pop3 = account.kind == AccountKind.POP3
    val gmail = account.kind == AccountKind.GMAIL
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    SetupScaffold(
        title = stringResource(R.string.account_servers),
        step = null,
        onBack = onBack,
        modifier = modifier,
        foot = {
            if (state.busy) {
                OutlinedButton({ model.cancelRun() }, button) { Text(stringResource(R.string.cancel)) }
            } else {
                Button({ model.saveServers() }, button) { Text(stringResource(R.string.servers_save)) }
                if (state.canSaveAnyway) {
                    OutlinedButton({ model.saveServers(anyway = true) }, button) {
                        Text(stringResource(R.string.servers_save_anyway))
                    }
                }
            }
        },
    ) {
        Text(account.title, style = MaterialTheme.typography.titleMedium)
        Hint(stringResource(R.string.servers_warning))
        state.problem?.let { ProblemWithLink(it.problem(ProviderPresets.byId(account.presetId), account.kind)) }
        if (!gmail) {
            Text(
                stringResource(if (pop3) R.string.incoming_pop3 else R.string.incoming_imap),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            SetupTextField(
                label = stringResource(R.string.field_server),
                value = form.host,
                onChange = model::setHost,
                marked = SetupField.HOST in errors,
                message = fieldMessage(SetupField.HOST, errors, state.problem),
                keyboardType = KeyboardType.Uri,
                autoCorrect = false,
            )
            SetupTextField(
                label = stringResource(R.string.field_port),
                value = form.port,
                onChange = model::setPort,
                marked = SetupField.PORT in errors,
                message = fieldMessage(SetupField.PORT, errors, state.problem),
                keyboardType = KeyboardType.Number,
            )
            if (pop3) SecurityChooser(form.security, model::setSecurity) else Hint(stringResource(R.string.imap_secure_hint))
        }
        SetupTextField(
            label = stringResource(R.string.field_user),
            value = form.user,
            onChange = model::setUser,
            marked = SetupField.USER in errors,
            message = fieldMessage(SetupField.USER, errors, state.problem),
            autoCorrect = false,
        )
        if (form.changesMailbox(account)) {
            Hint(stringResource(if (pop3) R.string.servers_pop3_hint else R.string.servers_reload_hint))
        }
        Text(
            stringResource(R.string.outgoing_smtp),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        if (account.smtp == null) Hint(stringResource(R.string.servers_no_smtp_hint))
        SetupTextField(
            label = stringResource(R.string.field_server),
            value = form.smtpHost,
            onChange = model::setSmtpHost,
            marked = SetupField.SMTP_HOST in errors,
            message = fieldMessage(SetupField.SMTP_HOST, errors, state.problem),
            keyboardType = KeyboardType.Uri,
            autoCorrect = false,
        )
        SetupTextField(
            label = stringResource(R.string.field_port),
            value = form.smtpPort,
            onChange = model::setSmtpPort,
            marked = SetupField.SMTP_PORT in errors,
            message = fieldMessage(SetupField.SMTP_PORT, errors, state.problem),
            keyboardType = KeyboardType.Number,
        )
        SecurityChooser(form.smtpSecurity, model::setSmtpSecurity)
        PasswordField(
            value = state.password,
            onChange = model::setPassword,
            marked = SetupField.PASSWORD in errors,
            message = fieldMessage(SetupField.PASSWORD, errors, state.problem),
            hint = stringResource(R.string.servers_password_hint),
            imeAction = ImeAction.Done,
        )
        if (state.busy) CircularProgressIndicator()
    }
    state.moveWaiting?.let { MoveDialog(it, model) }
}

/** A new mailbox with actions that still wait: they would go to a server that does not know the mails. */
@Composable
private fun MoveDialog(waiting: Int, model: AccountsViewModel) {
    AlertDialog(
        onDismissRequest = model::cancelMove,
        title = { Text(stringResource(R.string.servers_confirm_title)) },
        text = {
            Text(
                stringResource(R.string.servers_reload_hint) + "\n" +
                    pluralStringResource(R.plurals.servers_confirm_waiting, waiting, waiting),
            )
        },
        confirmButton = {
            TextButton({ model.confirmMove() }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.servers_confirm_go), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton({ model.cancelMove() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
