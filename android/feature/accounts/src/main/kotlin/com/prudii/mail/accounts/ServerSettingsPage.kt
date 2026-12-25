package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.Segments
import com.prudii.mail.ui.SettingsPane

/** The sub-text of the servers row on the account page: what is missing, or the incoming server. */
@Composable
internal fun serversRowText(account: AccountUi): String =
    if (account.smtp == null) stringResource(R.string.servers_no_smtp) else account.incoming.host

/** "Server settings": incoming and outgoing server of a password account; checked before anything is saved. */
@Composable
internal fun ServerSettingsPage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: (() -> Unit)?) {
    val form = state.servers ?: return
    val errors = state.errors
    val pop3 = account.kind == AccountKind.POP3
    val gmail = account.kind == AccountKind.GMAIL
    SettingsPane(
        stringResource(R.string.account_servers), onBack, stringResource(R.string.back), modifier,
        foot = {
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 12.dp))
                QuietButton(stringResource(R.string.cancel), { model.cancelRun() })
            } else {
                MainButton(stringResource(R.string.servers_save), { model.saveServers() })
                if (state.canSaveAnyway) {
                    QuietButton(stringResource(R.string.servers_save_anyway), { model.saveServers(anyway = true) }, Modifier.padding(top = 8.dp))
                }
            }
        },
    ) {
        NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Warning, account.title, stringResource(R.string.servers_warning))
        state.problem?.let {
            Spacer(Modifier.height(12.dp))
            ProblemBanner(it.problem(ProviderPresets.byId(account.presetId), account.kind))
        }
        SectionLabel(
            stringResource(if (gmail) R.string.field_user else if (pop3) R.string.incoming_pop3 else R.string.incoming_imap),
            first = state.problem == null,
        )
        RowCard {
            block {
                if (!gmail) {
                    SetupTextField(
                        label = stringResource(R.string.field_server),
                        value = form.host,
                        onChange = model::setHost,
                        marked = SetupField.HOST in errors,
                        message = fieldMessage(SetupField.HOST, errors, state.problem),
                        keyboardType = KeyboardType.Uri,
                        autoCorrect = false,
                    )
                    FieldGap()
                    SetupTextField(
                        label = stringResource(R.string.field_port),
                        value = form.port,
                        onChange = model::setPort,
                        marked = SetupField.PORT in errors,
                        message = fieldMessage(SetupField.PORT, errors, state.problem),
                        keyboardType = KeyboardType.Number,
                    )
                    FieldGap()
                    if (pop3) SecuritySegments(form.security, model::setSecurity) else Hint(stringResource(R.string.imap_secure_hint))
                    FieldGap()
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
                    Hint(
                        stringResource(if (pop3) R.string.servers_pop3_hint else R.string.servers_reload_hint),
                        Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
        SectionLabel(stringResource(R.string.outgoing_smtp))
        RowCard {
            block {
                if (account.smtp == null) Hint(stringResource(R.string.servers_no_smtp_hint), Modifier.padding(bottom = 12.dp))
                SetupTextField(
                    label = stringResource(R.string.field_server),
                    value = form.smtpHost,
                    onChange = model::setSmtpHost,
                    marked = SetupField.SMTP_HOST in errors,
                    message = fieldMessage(SetupField.SMTP_HOST, errors, state.problem),
                    keyboardType = KeyboardType.Uri,
                    autoCorrect = false,
                )
                FieldGap()
                SetupTextField(
                    label = stringResource(R.string.field_port),
                    value = form.smtpPort,
                    onChange = model::setSmtpPort,
                    marked = SetupField.SMTP_PORT in errors,
                    message = fieldMessage(SetupField.SMTP_PORT, errors, state.problem),
                    keyboardType = KeyboardType.Number,
                )
                FieldGap()
                SecuritySegments(form.smtpSecurity, model::setSmtpSecurity)
            }
        }
        SectionLabel(stringResource(R.string.field_password))
        RowCard {
            block {
                PasswordField(
                    value = state.password,
                    onChange = model::setPassword,
                    marked = SetupField.PASSWORD in errors,
                    message = fieldMessage(SetupField.PASSWORD, errors, state.problem),
                    hint = stringResource(R.string.servers_password_hint),
                    imeAction = ImeAction.Done,
                )
            }
        }
    }
    state.moveWaiting?.let { MoveDialog(it, model) }
}

@Composable
private fun FieldGap() = Spacer(Modifier.height(12.dp))

/** The way of the connection: two choices beside each other, or below each other where they do not fit. */
@Composable
private fun SecuritySegments(selected: MailSecurity, onPick: (MailSecurity) -> Unit) {
    Text(
        stringResource(R.string.field_security), Modifier.padding(bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Segments(
        listOf(MailSecurity.TLS to stringResource(R.string.security_tls), MailSecurity.STARTTLS to stringResource(R.string.security_starttls)),
        selected = selected, label = stringResource(R.string.field_security), onSelect = onPick,
    )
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
