package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity

/** Incoming and outgoing server, one page below the width of two columns. */
@Composable
internal fun ServersPage(state: SetupState, model: SetupViewModel, onBack: () -> Unit) {
    SetupScaffold(
        title = stringResource(R.string.servers_title),
        step = SetupPage.SERVERS.step(),
        onBack = onBack,
        foot = { FormFoot(state, model, SetupPage.SERVERS, wide = false) },
    ) {
        Banners(state)
        ServerFields(state, model)
    }
}

@Composable
internal fun SecurityChooser(selected: MailSecurity, onPick: (MailSecurity) -> Unit) {
    Text(stringResource(R.string.field_security), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected == MailSecurity.TLS, { onPick(MailSecurity.TLS) }, { Text(stringResource(R.string.security_tls)) })
        FilterChip(
            selected == MailSecurity.STARTTLS, { onPick(MailSecurity.STARTTLS) },
            { Text(stringResource(R.string.security_starttls)) },
        )
    }
}

@Composable
internal fun ColumnScope.ServerFields(state: SetupState, model: SetupViewModel) {
    val form = state.form
    val errors = state.errors
    val pop3 = form.kind == AccountKind.POP3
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
    if (pop3) {
        SecurityChooser(form.security, model::setSecurity)
        Hint(stringResource(R.string.pop3_inbox_only))
    } else {
        Hint(stringResource(R.string.imap_secure_hint))
    }
    SetupTextField(
        label = stringResource(R.string.field_user),
        value = form.user,
        onChange = model::setUser,
        marked = SetupField.USER in errors,
        message = fieldMessage(SetupField.USER, errors, state.problem),
        autoCorrect = false,
    )
    Hint(stringResource(R.string.user_hint))
    Text(
        stringResource(R.string.outgoing_smtp),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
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
        imeAction = ImeAction.Done,
    )
    SecurityChooser(form.smtpSecurity, model::setSmtpSecurity)
    Hint(stringResource(R.string.smtp_optional))
}
