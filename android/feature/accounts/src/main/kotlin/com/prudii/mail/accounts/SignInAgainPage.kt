package com.prudii.mail.accounts

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPresets

/**
 * "Sign in again": the account's own server and user stay; only the way in is asked for again. A password account asks
 * for the password, Gmail without app password for Google, Outlook for Microsoft. Mails and waiting actions stay.
 */
@Composable
internal fun SignInAgainPage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: () -> Unit) {
    val activity = LocalActivity.current
    val google = account.kind == AccountKind.GMAIL && !account.appPassword
    val microsoft = account.kind == AccountKind.OUTLOOK
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    SetupScaffold(
        title = stringResource(R.string.sign_again_title),
        step = null,
        onBack = onBack,
        modifier = modifier,
        foot = {
            if (state.busy) {
                OutlinedButton({ model.cancelRun() }, button) { Text(stringResource(R.string.cancel)) }
            } else {
                Button(
                    {
                        when {
                            google -> model.signAgainWithGoogle()
                            microsoft -> activity?.let(model::signAgainWithMicrosoft)
                            else -> model.signAgain()
                        }
                    },
                    button,
                    enabled = !google || model.googleAvailable,
                ) {
                    Text(
                        stringResource(
                            when {
                                google -> R.string.sign_in_google
                                microsoft -> R.string.sign_in_microsoft
                                else -> R.string.sign_again_button
                            },
                        ),
                    )
                }
            }
        },
    ) {
        Text(stringResource(R.string.sign_again_name, account.title), style = MaterialTheme.typography.titleMedium)
        Text(account.address, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.problem?.let { ProblemWithLink(it.problem(ProviderPresets.byId(account.presetId), account.kind)) }
        Hint(stringResource(R.string.sign_again_text))
        if (google && !model.googleAvailable) Hint(stringResource(R.string.google_no_play))
        if (!google && !microsoft) {
            PasswordField(
                value = state.password,
                onChange = model::setPassword,
                marked = SetupField.PASSWORD in state.errors,
                message = fieldMessage(SetupField.PASSWORD, state.errors, state.problem),
                hint = null,
                imeAction = ImeAction.Done,
            )
        }
        if (state.busy) CircularProgressIndicator(Modifier.padding(top = 8.dp))
    }
}
