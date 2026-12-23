package com.prudii.mail.proto

import com.prudii.mail.*
import com.prudii.mail.account.*
import com.prudii.mail.accounts.Pop3RulePane
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.prudii.mail.R
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import kotlinx.coroutines.launch

/** [saved] is the account being edited, null for a new one. */
@Composable
fun AccountFormPane(
    form: AccountForm,
    saved: MailAccount?,
    onChange: (AccountForm) -> Unit,
    onSave: suspend (ServerSettings, password: String) -> SaveResult,
    signIn: SignInActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Plain remember on purpose: a password must not get into the saved instance state.
    var password by remember(form.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SaveResult?>(null) }
    val scope = rememberCoroutineScope()

    NoScreenshots()
    BackHandler(onBack = onClose)

    val change = { changed: AccountForm ->
        result = null
        onChange(changed)
    }
    val errors = if (form.submitted) form.errors() else emptySet()
    val passwordError = when {
        password.isNotEmpty() -> null
        form.passwordTyped -> R.string.form_password_again
        result == SaveResult.PASSWORD_NEEDED -> {
            val moved = form.server()?.let { saved?.server?.sameMailboxAs(it) } == false
            if (moved) R.string.form_password_moved else R.string.form_password_error
        }
        form.submitted && saved == null -> R.string.form_password_error
        else -> null
    }

    fun save() {
        change(form.copy(submitted = true))
        val server = form.server() ?: return
        if (password.isEmpty() && (saved == null || form.passwordTyped)) return
        saving = true
        scope.launch {
            result = onSave(server, password)
            saving = false
            if (result == SaveResult.SAVED) onClose()
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(if (saved == null) R.string.form_new else R.string.form_edit))
        if (saved == null) {
            Choice(
                R.string.form_kind,
                listOf(
                    AccountKind.GMAIL to stringResource(R.string.form_kind_gmail),
                    AccountKind.OUTLOOK to stringResource(R.string.form_kind_outlook),
                    AccountKind.IMAP to "IMAP",
                    AccountKind.POP3 to "POP3",
                ),
                form.kind,
            ) { change(form.withKind(it)) }
        }
        if (form.kind == AccountKind.GMAIL || form.kind == AccountKind.OUTLOOK) {
            SignInSection(form.kind, form.id, saved, signIn, onSaved = onClose)
            TextButton(onClose) { Text(stringResource(R.string.cancel)) }
            return@Column
        }
        Field(
            form.host, { change(form.copy(host = it)) }, R.string.form_host,
            R.string.form_host_error.takeIf { FormField.HOST in errors },
            KeyboardType.Uri,
        )
        if (form.kind == AccountKind.POP3) {
            Choice(
                R.string.form_security,
                listOf(MailSecurity.TLS to "TLS", MailSecurity.STARTTLS to "STARTTLS"),
                form.security,
            ) { change(form.withSecurity(it)) }
        } else {
            Hint(stringResource(R.string.form_security_imap))
        }
        Field(
            form.port, { change(form.copy(port = it)) }, R.string.form_port,
            R.string.form_port_error.takeIf { FormField.PORT in errors },
            KeyboardType.Number,
        )
        Field(
            form.user, { change(form.copy(user = it)) }, R.string.form_user,
            R.string.form_user_error.takeIf { FormField.USER in errors },
            KeyboardType.Email,
        )
        Field(
            password,
            {
                password = it
                change(form.copy(passwordTyped = it.isNotEmpty()))
            },
            R.string.form_password,
            passwordError,
            KeyboardType.Password,
            hint = R.string.form_password_keep.takeIf { saved != null },
            hidden = true,
        )
        if (form.kind == AccountKind.POP3) {
            Pop3RulePane(
                rule = form.pop3Rule,
                onChange = { rule ->
                    val kept = if (rule.keep == form.pop3Rule.keep) form else form.withKeep(rule.keep)
                    change(kept.withLocal(rule.withLocal))
                },
                saved = saved?.server?.pop3Rule,
                daysText = form.daysText,
                onDaysText = { change(form.withDaysText(it)) },
            )
        }
        if (result == SaveResult.FAILED) {
            Text(
                stringResource(R.string.form_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(::save, enabled = !saving && !form.daysWrong()) { Text(stringResource(R.string.save)) }
            TextButton(onClose) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun NoScreenshots() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
private fun <T> Choice(
    @StringRes label: Int,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) = Column {
    Hint(stringResource(label))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, name) in options) {
            FilterChip(value == selected, { onSelect(value) }, { Text(name) })
        }
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    @StringRes label: Int,
    @StringRes error: Int?,
    keyboard: KeyboardType,
    @StringRes hint: Int? = null,
    hidden: Boolean = false,
) = OutlinedTextField(
    value = value,
    // A pasted line break has no meaning in any of these fields.
    onValueChange = { onChange(it.filterNot { char -> char == '\n' || char == '\r' }) },
    modifier = Modifier.fillMaxWidth(),
    label = { Text(stringResource(label)) },
    supportingText = (error ?: hint)?.let { { Text(stringResource(it)) } },
    isError = error != null,
    singleLine = true,
    visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(
        keyboardType = keyboard,
        autoCorrectEnabled = false,
        imeAction = if (hidden) ImeAction.Done else ImeAction.Next,
    ),
)
