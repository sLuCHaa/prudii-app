package com.prudii.mail.accounts

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SettingsPane

/**
 * "Sign in again": the account's own server and user stay; only the way in is asked for again. A password account asks
 * for the password, Gmail without app password for Google, Outlook for Microsoft. Mails and waiting actions stay.
 */
@Composable
internal fun SignInAgainPage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: (() -> Unit)?) {
    val activity = LocalActivity.current
    val google = account.kind == AccountKind.GMAIL && !account.appPassword
    val microsoft = account.kind == AccountKind.OUTLOOK
    SettingsPane(
        stringResource(R.string.sign_again_title), onBack, stringResource(R.string.back), modifier,
        foot = {
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 12.dp))
                QuietButton(stringResource(R.string.cancel), { model.cancelRun() })
            } else {
                MainButton(
                    stringResource(
                        when {
                            google -> R.string.sign_in_google
                            microsoft -> R.string.sign_in_microsoft
                            else -> R.string.sign_again_button
                        },
                    ),
                    {
                        when {
                            google -> model.signAgainWithGoogle()
                            microsoft -> activity?.let(model::signAgainWithMicrosoft)
                            else -> model.signAgain()
                        }
                    },
                    enabled = !google || model.googleAvailable,
                )
            }
        },
    ) {
        RowCard {
            block {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    AccountCircle(account.title, account.color, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.sign_again_name, account.title), style = MaterialTheme.typography.titleMedium)
                        Text(account.address, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Warning, null, stringResource(R.string.sign_again_text))
        state.problem?.let {
            Spacer(Modifier.height(12.dp))
            ProblemBanner(it.problem(ProviderPresets.byId(account.presetId), account.kind))
        }
        if (google && !model.googleAvailable) {
            Spacer(Modifier.height(12.dp))
            NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Warning, null, stringResource(R.string.google_no_play))
        }
        if (!google && !microsoft) {
            Spacer(Modifier.height(12.dp))
            RowCard {
                block {
                    PasswordField(
                        value = state.password,
                        onChange = model::setPassword,
                        marked = SetupField.PASSWORD in state.errors,
                        message = fieldMessage(SetupField.PASSWORD, state.errors, state.problem),
                        hint = null,
                        imeAction = ImeAction.Done,
                    )
                }
            }
        }
    }
}
