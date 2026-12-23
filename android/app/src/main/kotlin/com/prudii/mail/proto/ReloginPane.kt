package com.prudii.mail.proto

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.prudii.mail.R
import com.prudii.mail.account.MailAccount
import com.prudii.mail.account.SaveResult
import com.prudii.mail.data.AccountKind
import kotlinx.coroutines.launch

/**
 * "Neu anmelden" for an account that exists: Gmail and Outlook sign in again in the browser, every other
 * account gets one password field. Setting up a new account is the job of the setup route.
 */
@Composable
fun ReloginPane(
    account: MailAccount,
    actions: ProtoActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    BackHandler(onBack = onClose)
    val kind = account.server.kind
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(R.string.login_again))
        if (kind == AccountKind.GMAIL || kind == AccountKind.OUTLOOK) {
            SignInSection(kind, account.id, account, actions.signIn, onSaved = onClose)
            TextButton(onClose) { Text(stringResource(R.string.cancel)) }
        } else {
            PasswordAgain(account, actions, onClose)
        }
    }
}

@Composable
private fun PasswordAgain(account: MailAccount, actions: ProtoActions, onClose: () -> Unit) {
    // Plain remember on purpose: a password must not get into the saved instance state.
    var password by remember(account.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    OutlinedTextField(
        value = password,
        onValueChange = { password = it.filterNot { char -> char == '\n' || char == '\r' } },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.form_password)) },
        supportingText = {
            Text(stringResource(if (failed) R.string.form_failed else R.string.form_password_again))
        },
        isError = failed,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            {
                saving = true
                scope.launch {
                    val result = actions.saveAccount(account.id, account.server, password)
                    saving = false
                    failed = result != SaveResult.SAVED
                    if (!failed) onClose()
                }
            },
            enabled = !saving && password.isNotEmpty(),
        ) { Text(stringResource(R.string.save)) }
        TextButton(onClose) { Text(stringResource(R.string.cancel)) }
    }
}
