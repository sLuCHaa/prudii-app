package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SignInWay

/** Notice and problem, above the fields. */
@Composable
internal fun ColumnScope.Banners(state: SetupState) {
    state.notice?.let { NoticeBanner(it) }
    state.problem?.let { ProblemWithLink(it.problem(state.form.preset, state.form.kind)) }
}

/** The main button: "Connect" or "Next", or after a failed check "Try again" and maybe "Connect anyway". */
@Composable
internal fun ColumnScope.FormFoot(state: SetupState, model: SetupViewModel, page: SetupPage, wide: Boolean) {
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (state.problem is SetupProblem.Failed) {
        Button({ model.connect() }, button) { Text(stringResource(R.string.retry)) }
        if (state.canConnectAnyway) {
            OutlinedButton({ model.connectAnyway() }, button) { Text(stringResource(R.string.connect_anyway)) }
        }
    } else {
        val label = if (page != SetupPage.POP3_RULE && state.form.startsCheck(page, wide)) R.string.connect else R.string.next
        Button({ model.next(wide) }, button) { Text(stringResource(label)) }
    }
}

/** The way in with a password; manual setups also get the servers beside it when there is room. */
@Composable
internal fun SignInPage(state: SetupState, model: SetupViewModel, wide: Boolean, googleAvailable: Boolean, onBack: () -> Unit) {
    val form = state.form
    val side = wide && form.manual
    SetupScaffold(
        title = stringResource(if (form.manual) R.string.provider_manual else R.string.signin_title),
        step = SetupPage.SIGN_IN.step(),
        onBack = onBack,
        wide = side,
        foot = { FormFoot(state, model, SetupPage.SIGN_IN, side) },
    ) {
        Banners(state)
        if (side) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AccessFields(state, model, googleAvailable)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ServerFields(state, model)
                }
            }
        } else {
            AccessFields(state, model, googleAvailable)
        }
    }
}

@Composable
internal fun ColumnScope.AccessFields(state: SetupState, model: SetupViewModel, googleAvailable: Boolean) {
    val form = state.form
    val preset = form.preset
    val errors = state.errors
    if (preset != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProviderBadge(preset)
            Text(preset.name, style = MaterialTheme.typography.titleMedium)
        }
    }
    if (form.canChooseKind) {
        Text(stringResource(R.string.protocol), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(form.kind != AccountKind.POP3, { model.setKind(AccountKind.IMAP) }, { Text("IMAP") })
            FilterChip(form.kind == AccountKind.POP3, { model.setKind(AccountKind.POP3) }, { Text("POP3") })
        }
    }
    SetupTextField(
        label = stringResource(R.string.field_address),
        value = form.address,
        onChange = model::setAddress,
        marked = SetupField.ADDRESS in errors,
        message = fieldMessage(SetupField.ADDRESS, errors, state.problem),
        keyboardType = KeyboardType.Email,
        autoCorrect = false,
    )
    PasswordField(
        value = state.password,
        onChange = model::setPassword,
        marked = SetupField.PASSWORD in errors,
        message = fieldMessage(SetupField.PASSWORD, errors, state.problem),
        hint = null,
        imeAction = ImeAction.Next,
    )
    val google = preset?.signIn == SignInWay.GOOGLE
    val hint = when {
        form.manual -> R.string.password_hint_manual
        google && !googleAvailable -> R.string.google_no_play
        preset?.appPasswordOnly == true || google -> R.string.app_password_hint
        else -> R.string.password_hint
    }
    Hint(stringResource(hint))
    val appPasswordPage = if (form.kind == AccountKind.POP3) preset?.pop3AppPasswordUrl ?: preset?.appPasswordUrl else preset?.appPasswordUrl ?: preset?.pop3AppPasswordUrl
    if (preset != null && appPasswordPage != null && (preset.appPasswordOnly || google)) {
        LinkButton(stringResource(R.string.create_app_password), appPasswordPage)
    }
    if (preset != null && form.kind == AccountKind.POP3 && preset.pop3EnableUrl != null) {
        Hint(stringResource(R.string.pop3_enable_hint, preset.name))
        LinkButton(stringResource(R.string.pop3_enable_link), preset.pop3EnableUrl!!)
    }
    SetupTextField(
        label = stringResource(R.string.field_display_name),
        value = form.displayName,
        onChange = model::setDisplayName,
        imeAction = ImeAction.Done,
    )
    ColorPicker(form.color, model::setColor)
}

/** The start of the sign-in in the browser: Google or Microsoft. */
@Composable
internal fun BrowserStart(
    state: SetupState,
    model: SetupViewModel,
    googleAvailable: Boolean,
    onGoogle: () -> Unit,
    onMicrosoft: () -> Unit,
    onBack: () -> Unit,
) {
    val google = state.form.preset?.signIn == SignInWay.GOOGLE
    SetupScaffold(
        title = stringResource(R.string.signin_title),
        step = SetupPage.BROWSER.step(),
        onBack = onBack,
        foot = {
            Button(
                { if (google) onGoogle() else onMicrosoft() },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(if (google) R.string.sign_in_google else R.string.sign_in_microsoft)) }
            if (google && googleAvailable) {
                TextButton({ model.switchToAppPassword(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.use_app_password))
                }
            }
        },
    ) {
        Banners(state)
        state.form.preset?.let { ProviderBadge(it) }
        Text(stringResource(R.string.browser_text), style = MaterialTheme.typography.bodyLarge)
    }
}
