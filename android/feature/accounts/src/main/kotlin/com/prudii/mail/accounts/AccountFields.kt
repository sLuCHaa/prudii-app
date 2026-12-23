package com.prudii.mail.accounts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.ProviderPreset
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.ui.PrudiiIcons

/** A text field that tells TalkBack when it is marked. [message] is shown below it, or null for the mark alone. */
@Composable
internal fun SetupTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    marked: Boolean = false,
    message: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    hint: String? = null,
    visual: VisualTransformation = VisualTransformation.None,
    autoCorrect: Boolean = true,
) {
    val markText = message ?: label
    OutlinedTextField(
        value = value,
        onValueChange = {
            onChange(if (keyboardType == KeyboardType.Password) it else it.filterNot { char -> char == '\n' || char == '\r' })
        },
        modifier = modifier.fillMaxWidth().semantics { if (marked) error(markText) },
        label = { Text(label) },
        supportingText = when {
            marked && message != null -> ({ Text(message) })
            hint != null -> ({ Text(hint) })
            else -> null
        },
        isError = marked,
        singleLine = true,
        visualTransformation = visual,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = autoCorrect,
        ),
    )
}

/** The password: an eye-less toggle, no suggestions, and password managers can fill it. */
@Composable
internal fun PasswordField(
    value: String,
    onChange: (String) -> Unit,
    marked: Boolean,
    message: String?,
    hint: String?,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Box(Modifier.semantics { contentType = ContentType.Password }) {
            Column {
                SetupTextField(
                    label = stringResource(R.string.field_password),
                    value = value,
                    onChange = onChange,
                    marked = marked,
                    message = message,
                    hint = hint,
                    keyboardType = KeyboardType.Password,
                    imeAction = imeAction,
                    visual = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                    autoCorrect = false,
                )
            }
        }
        TextButton({ shown = !shown }, Modifier.align(Alignment.End)) {
            Text(stringResource(if (shown) R.string.hide_password else R.string.show_password))
        }
    }
}

/** A circle with the first letter, in the colour of the provider. */
@Composable
internal fun ProviderBadge(preset: ProviderPreset, modifier: Modifier = Modifier) {
    val color = Color(preset.color)
    Box(modifier.size(40.dp).clip(CircleShape).background(color), Alignment.Center) {
        Text(
            preset.name.take(1),
            color = if (color.luminance() > 0.5f) Color.Black else Color.White,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun Color.luminance() = 0.299f * red + 0.587f * green + 0.114f * blue

/** The colours of the account, as in the settings. */
@Composable
internal fun ColorPicker(selected: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.account_color), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ACCOUNT_COLORS.forEachIndexed { index, color ->
                val name = stringResource(R.string.color_n, index + 1, ACCOUNT_COLORS.size)
                val on = color == selected
                Box(
                    Modifier.size(48.dp)
                        .selectable(on, role = Role.RadioButton, onClick = { onPick(color) })
                        .semantics { contentDescription = name },
                    Alignment.Center,
                ) {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(Color(color)).then(
                            if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier,
                        ),
                        Alignment.Center,
                    ) {
                        if (on) Icon(painterResource(PrudiiIcons.Selected), null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

/** A text that opens a web page. */
@Composable
internal fun LinkButton(text: String, url: String, modifier: Modifier = Modifier) {
    val handler = LocalUriHandler.current
    TextButton({ runCatching { handler.openUri(url) } }, modifier) { Text(text) }
}

/** What the screen says about a problem: a title, a text, the reply of the server, and a hint for a field. */
internal data class ProblemTexts(val title: Int, val body: Int, val reply: String? = null, val warning: Boolean = false)

internal fun SetupProblem.texts(): ProblemTexts = when (this) {
    is SetupProblem.Failed -> result.texts()
    is SetupProblem.Google, SetupProblem.GoogleAskedAgain, is SetupProblem.Microsoft ->
        ProblemTexts(R.string.problem_other_title, R.string.problem_other)
}

private fun SetupResult.texts(): ProblemTexts = when (this) {
    is SetupResult.Refused -> ProblemTexts(R.string.problem_login_title, R.string.problem_login, reply?.text)
    is SetupResult.Trouble -> result.texts()
    SetupResult.Offline -> ProblemTexts(R.string.problem_offline_title, R.string.problem_offline)
    is SetupResult.AlreadyThere, SetupResult.OtherAccount ->
        ProblemTexts(R.string.problem_exists_title, R.string.problem_exists)
    SetupResult.NotSaved -> ProblemTexts(R.string.problem_notsaved_title, R.string.problem_notsaved)
    SetupResult.NoMailbox, SetupResult.Done -> ProblemTexts(R.string.problem_other_title, R.string.problem_other)
}

private fun CheckResult.texts(): ProblemTexts = when (this) {
    is CheckResult.LoginRefused -> ProblemTexts(R.string.problem_login_title, R.string.problem_login, reply?.text)
    CheckResult.Locked -> ProblemTexts(R.string.problem_locked_title, R.string.problem_locked, warning = true)
    CheckResult.TryLater -> ProblemTexts(R.string.problem_later_title, R.string.problem_later, warning = true)
    CheckResult.NoUidl -> ProblemTexts(R.string.problem_uidl_title, R.string.problem_uidl)
    CheckResult.Ok -> ProblemTexts(R.string.problem_other_title, R.string.problem_other)
    is CheckResult.Failed -> when (trouble) {
        ConnectionTrouble.HOST_NOT_FOUND -> ProblemTexts(R.string.problem_host_title, R.string.problem_host)
        ConnectionTrouble.UNREACHABLE -> ProblemTexts(R.string.problem_unreachable_title, R.string.problem_unreachable)
        ConnectionTrouble.INSECURE -> ProblemTexts(R.string.problem_insecure_title, R.string.problem_insecure)
        ConnectionTrouble.NO_ENCRYPTION ->
            ProblemTexts(R.string.problem_noencryption_title, R.string.problem_noencryption)
        ConnectionTrouble.SERVER -> ProblemTexts(R.string.problem_server_title, R.string.problem_server)
    }
}

/** True if the host that was not found should get the hint about typing errors. */
internal fun SetupProblem?.hostNotFound(): Boolean =
    (this as? SetupProblem.Failed)?.result.let { it is SetupResult.Trouble && (it.result as? CheckResult.Failed)?.trouble == ConnectionTrouble.HOST_NOT_FOUND }

/** Icon, frame, title and text, so that the colour is not the only sign. Above the fields. */
@Composable
internal fun ProblemBanner(texts: ProblemTexts, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.fillMaxWidth()
            .background(colors.errorContainer, shape)
            .border(1.dp, colors.error, shape)
            .padding(12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(PrudiiIcons.Warning), null, tint = colors.error)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(texts.title), color = colors.onErrorContainer,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(stringResource(texts.body), color = colors.onErrorContainer)
            if (texts.reply != null) {
                Text(stringResource(R.string.problem_reply, texts.reply), color = colors.onErrorContainer)
            }
        }
    }
}

/** A quiet note: the password is gone, or the browser sign-in was interrupted. */
@Composable
internal fun NoticeBanner(notice: SetupNotice, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Text(
        stringResource(if (notice == SetupNotice.PASSWORD_LOST) R.string.password_lost else R.string.browser_lost),
        modifier.fillMaxWidth()
            .background(colors.secondaryContainer, shape)
            .padding(12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = colors.onSecondaryContainer,
    )
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** The message under a marked field, or null if it needs none. */
@Composable
internal fun fieldMessage(field: SetupField, errors: Set<SetupField>, problem: SetupProblem?): String? {
    if (field !in errors) return null
    if (problem != null) {
        return if (field == SetupField.HOST && problem.hostNotFound()) stringResource(R.string.hostname_hint) else null
    }
    return stringResource(
        when (field) {
            SetupField.ADDRESS -> R.string.error_address
            SetupField.PASSWORD -> R.string.error_password
            SetupField.USER -> R.string.error_user
            SetupField.HOST, SetupField.SMTP_HOST -> R.string.error_server
            SetupField.PORT, SetupField.SMTP_PORT -> R.string.error_port
            SetupField.DAYS -> R.string.pop3_days_error
        },
    )
}
