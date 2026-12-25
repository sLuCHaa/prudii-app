package com.prudii.mail.accounts

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPreset
import com.prudii.mail.mail.auth.GoogleTrouble
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.ui.PrudiiIcons

/** A second sentence under the text. [arg] fills the one placeholder, if the text has one. */
data class ProblemHint(@StringRes val res: Int, val arg: String? = null)

data class ProblemLink(@StringRes val label: Int, val url: String)

/**
 * What the screen says about a failed setup. [reply] is the server's own wording and is shown as plain text.
 * [number] is a code for the owner to report; only the cases that cannot be explained have one.
 * [field] is the field that leads to the problem, if any.
 */
data class Problem(
    @StringRes val title: Int,
    @StringRes val text: Int,
    val hint: ProblemHint? = null,
    val reply: String? = null,
    val number: String? = null,
    val field: SetupField? = null,
    val link: ProblemLink? = null,
    /** Not an error in the input, so yellow and without a marked field. */
    val warning: Boolean = false,
) {
    override fun toString() = "Problem(redacted)"
}

private fun ServerPart.host() = if (this == ServerPart.INCOMING) SetupField.HOST else SetupField.SMTP_HOST
private fun ServerPart.port() = if (this == ServerPart.INCOMING) SetupField.PORT else SetupField.SMTP_PORT

/** Null for [SetupResult.Done]. */
fun SetupResult.problem(preset: ProviderPreset?, kind: AccountKind): Problem? = when (this) {
    SetupResult.Done -> null
    SetupResult.Offline -> OFFLINE
    is SetupResult.Refused -> login(part, reply?.text, preset, kind)
    is SetupResult.Trouble -> result.problem(part, preset, kind)
    is SetupResult.AlreadyThere ->
        Problem(R.string.problem_exists_title, R.string.problem_exists, field = SetupField.ADDRESS)
    SetupResult.NoMailbox -> Problem(R.string.problem_nomailbox_title, R.string.problem_nomailbox)
    SetupResult.OtherAccount -> Problem(R.string.problem_otheraccount_title, R.string.problem_otheraccount)
    SetupResult.NotSaved -> Problem(R.string.problem_notsaved_title, R.string.problem_notsaved)
    SetupResult.PasswordNeeded -> Problem(R.string.problem_password_needed_title, R.string.problem_password_needed)
}

/** Always a problem: the sign-in in the browser failed, or the setup did. */
fun SetupProblem.problem(preset: ProviderPreset?, kind: AccountKind): Problem = when (this) {
    is SetupProblem.Failed -> result.problem(preset, kind) ?: Problem(R.string.problem_other_title, R.string.problem_other)
    SetupProblem.GoogleAskedAgain -> Problem(R.string.problem_google_again_title, R.string.problem_google_again)
    is SetupProblem.Google -> when (trouble) {
        GoogleTrouble.CANCELLED -> Problem(R.string.problem_cancelled_title, R.string.problem_google_cancelled)
        GoogleTrouble.OFFLINE -> OFFLINE
        GoogleTrouble.NOT_ALLOWED -> Problem(R.string.problem_google_notallowed_title, R.string.problem_google_notallowed)
        GoogleTrouble.OTHER ->
            Problem(R.string.problem_google_other_title, R.string.problem_google_other, number = code?.toString())
    }
    is SetupProblem.Microsoft -> when (trouble) {
        MicrosoftTrouble.NEEDS_LOGIN -> Problem(R.string.problem_ms_login_title, R.string.problem_ms_login)
        MicrosoftTrouble.DECLINED -> Problem(R.string.problem_ms_declined_title, R.string.problem_ms_declined)
        MicrosoftTrouble.CANCELLED -> Problem(
            R.string.problem_cancelled_title, R.string.problem_ms_cancelled,
            hint = ProblemHint(R.string.problem_hint_admin),
        )
        MicrosoftTrouble.TEMPORARY -> Problem(R.string.problem_ms_temporary_title, R.string.problem_ms_temporary)
        MicrosoftTrouble.REFUSED ->
            Problem(R.string.problem_ms_refused_title, R.string.problem_ms_refused, number = code)
        MicrosoftTrouble.ADMIN_CONSENT -> Problem(R.string.problem_ms_admin_title, R.string.problem_ms_admin)
        MicrosoftTrouble.OFFLINE -> OFFLINE
    }
}

private val OFFLINE = Problem(R.string.problem_offline_title, R.string.problem_offline)

private fun login(part: ServerPart, reply: String?, preset: ProviderPreset?, kind: AccountKind): Problem {
    val base = Problem(R.string.problem_login_title, R.string.problem_login, reply = reply, field = SetupField.PASSWORD)
    if (part == ServerPart.OUTGOING) return base.copy(hint = ProblemHint(R.string.problem_smtp), field = SetupField.SMTP_HOST)
    preset ?: return base
    return when {
        preset.id == "fastmail" || preset.id == "apple" -> base.copy(
            hint = ProblemHint(R.string.problem_hint_app_password),
            link = preset.appPasswordUrl?.let { ProblemLink(R.string.create_app_password, it) },
        )
        kind == AccountKind.POP3 && preset.pop3EnableUrl != null -> base.copy(
            hint = ProblemHint(R.string.problem_hint_pop3, preset.name),
            link = ProblemLink(R.string.pop3_enable_link, preset.pop3EnableUrl!!),
        )
        else -> base
    }
}

private fun CheckResult.problem(part: ServerPart, preset: ProviderPreset?, kind: AccountKind): Problem {
    val base = when (this) {
        is CheckResult.LoginRefused -> return login(part, reply?.text, preset, kind)
        CheckResult.Locked -> Problem(R.string.problem_locked_title, R.string.problem_locked, warning = true)
        CheckResult.TryLater -> Problem(R.string.problem_later_title, R.string.problem_later, warning = true)
        CheckResult.NoUidl -> Problem(R.string.problem_uidl_title, R.string.problem_uidl)
        CheckResult.Ok -> Problem(R.string.problem_other_title, R.string.problem_other)
        is CheckResult.Failed -> when (trouble) {
            ConnectionTrouble.HOST_NOT_FOUND ->
                Problem(R.string.problem_host_title, R.string.problem_host, field = part.host())
            ConnectionTrouble.UNREACHABLE ->
                Problem(R.string.problem_unreachable_title, R.string.problem_unreachable, field = part.port())
            ConnectionTrouble.INSECURE ->
                Problem(R.string.problem_insecure_title, R.string.problem_insecure, field = part.port())
            ConnectionTrouble.NO_ENCRYPTION ->
                Problem(R.string.problem_noencryption_title, R.string.problem_noencryption, field = part.port())
            ConnectionTrouble.SERVER -> Problem(R.string.problem_server_title, R.string.problem_server)
        }
    }
    return if (part == ServerPart.OUTGOING) base.copy(hint = ProblemHint(R.string.problem_smtp)) else base
}

/** Icon, title and text, so that the colour is not the only sign, and below them the link of the problem. Above the fields. */
@Composable
internal fun ProblemBanner(problem: Problem, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val back = if (problem.warning) colors.tertiaryContainer else colors.errorContainer
    val front = if (problem.warning) colors.onTertiaryContainer else colors.onErrorContainer
    val style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp)
    Row(
        modifier.fillMaxWidth().background(back, MaterialTheme.shapes.large).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(PrudiiIcons.Warning), null, Modifier.size(22.dp), tint = front)
        Column(Modifier.weight(1f)) {
            Column(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(problem.title), color = front, style = style, fontWeight = FontWeight.SemiBold)
                Text(stringResource(problem.text), color = front, style = style)
                problem.hint?.let { hint ->
                    Text(if (hint.arg == null) stringResource(hint.res) else stringResource(hint.res, hint.arg), color = front, style = style)
                }
                // Plain text: a reply with an address in it is not a link.
                problem.reply?.let { Text(stringResource(R.string.problem_reply, it), color = front, style = style) }
                problem.number?.let { Text(stringResource(R.string.problem_number, it), color = front, style = MaterialTheme.typography.bodySmall) }
            }
            problem.link?.let { LinkButton(stringResource(it.label), it.url, Modifier.padding(top = 4.dp).offset(x = (-12).dp), front) }
        }
    }
}
