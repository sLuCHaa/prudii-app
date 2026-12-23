package com.prudii.mail.proto

import com.prudii.mail.*
import com.prudii.mail.account.*
import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.R
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.auth.GoogleAuthException
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.graph.OUTLOOK_IMAP_HOST
import com.prudii.mail.mail.pop3.Pop3Security
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Status code of a cancelled Google dialog. */
private const val GOOGLE_CANCELED = 16

/** What the sign-in buttons need from the rest of the app. */
class SignInActions(
    val googleAvailable: () -> Boolean,
    val googleChooser: () -> Intent,
    val googleAuthorize: suspend (email: String) -> GoogleGrant,
    val googleGrant: (Intent?) -> GoogleGrant,
    val microsoftSignIn: suspend (loginHint: String?) -> MicrosoftLogin,
    val save: suspend (id: String, ServerSettings) -> SaveResult,
)

internal fun gmailServer(email: String) =
    ServerSettings(AccountKind.GMAIL, GMAIL_HOST, 993, Pop3Security.TLS, email)

internal fun outlookServer(login: MicrosoftLogin) = ServerSettings(
    AccountKind.OUTLOOK, OUTLOOK_IMAP_HOST, 993, Pop3Security.TLS, login.user, login.loginId,
)

/** The text with the error number, so that the owner can report it. */
internal sealed interface SignInError {
    data class Google(val code: Int) : SignInError
    data class Microsoft(val code: String) : SignInError
    data object NotSaved : SignInError
    data object OtherAccount : SignInError
}

@StringRes
private fun SignInError.text() = when (this) {
    is SignInError.Google -> R.string.signin_google_error
    is SignInError.Microsoft -> R.string.signin_microsoft_error
    SignInError.NotSaved -> R.string.form_failed
    SignInError.OtherAccount -> R.string.signin_other_account
}

private fun SignInError.number(): Any? = when (this) {
    is SignInError.Google -> code
    is SignInError.Microsoft -> code
    else -> null
}

/**
 * The only control of a Gmail or Outlook account in the form: one button, no fields. A
 * cancelled sign-in leaves everything as it was, without an error.
 */
@Composable
internal fun SignInSection(
    kind: AccountKind,
    id: String,
    saved: MailAccount?,
    actions: SignInActions,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(kind) { mutableStateOf(false) }
    var error by remember(kind) { mutableStateOf<SignInError?>(null) }
    // The account being asked for consent, while the Play services dialog is open.
    var consentFor by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun save(server: ServerSettings) {
        when (actions.save(id, server)) {
            SaveResult.SAVED -> onSaved()
            SaveResult.OTHER_ACCOUNT -> error = SignInError.OtherAccount
            else -> error = SignInError.NotSaved
        }
    }

    /** Runs a step; a refusal shows its number, a cancellation nothing. */
    fun step(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GoogleAuthException) {
                if (e.code != GOOGLE_CANCELED) error = SignInError.Google(e.code)
            } catch (e: MicrosoftAuthException) {
                if (e.trouble != MicrosoftTrouble.CANCELLED) error = SignInError.Microsoft(e.code ?: e.trouble.name)
            } finally {
                // Stays busy while the Play services dialog is open.
                if (consentFor == null) busy = false
            }
        }
    }

    val consent = rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        val email = consentFor
        consentFor = null
        if (email == null) {
            busy = false
            return@rememberLauncherForActivityResult
        }
        // Not only on RESULT_OK: the data says whether it was a cancellation or a real error.
        step {
            if (actions.googleGrant(result.data) is GoogleGrant.Token) save(gmailServer(email))
        }
    }
    val chooser = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result.resultCode != Activity.RESULT_OK || email == null) {
            busy = false
            return@rememberLauncherForActivityResult
        }
        step {
            when (val grant = actions.googleAuthorize(email)) {
                is GoogleGrant.Token -> save(gmailServer(email))
                is GoogleGrant.Consent -> {
                    consentFor = email
                    consent.launch(IntentSenderRequest.Builder(grant.intent).build())
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val google = kind == AccountKind.GMAIL
        if (google && !actions.googleAvailable()) {
            Text(stringResource(R.string.signin_no_play))
            return@Column
        }
        Button(
            onClick = {
                error = null
                busy = true
                if (google) {
                    chooser.launch(actions.googleChooser())
                } else {
                    step { save(outlookServer(actions.microsoftSignIn(saved?.server?.user))) }
                }
            },
            enabled = !busy,
        ) {
            Text(stringResource(if (google) R.string.signin_google else R.string.signin_microsoft))
        }
        error?.let {
            val number = it.number()
            Text(
                if (number == null) stringResource(it.text()) else stringResource(it.text(), number),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
