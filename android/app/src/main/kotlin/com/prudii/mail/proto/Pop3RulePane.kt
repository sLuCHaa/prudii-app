package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.R
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.PrudiiIcons

/**
 * What a POP3 fetch does with mail on the server. Nothing is stored here: the caller saves with the rest of the form.
 * [saved] is the stored rule of an account that exists; without it, no hint about mails already fetched is shown.
 * [daysText] is what is typed in the days field, which may be wrong; [onChange] only gets valid rules.
 */
@Composable
fun Pop3RulePane(
    rule: Pop3Rule,
    onChange: (Pop3Rule) -> Unit,
    modifier: Modifier = Modifier,
    saved: Pop3Rule? = null,
    daysText: String = rule.days.toString(),
    onDaysText: (String) -> Unit = { text ->
        text.trim().toIntOrNull()?.takeIf { it in 1..365 }?.let { onChange(rule.copy(days = it)) }
    },
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
        stringResource(R.string.pop3_rule_title),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            rule.keep == Pop3Keep.KEEP, { onChange(rule.copy(keep = Pop3Keep.KEEP)) },
            { Text(stringResource(R.string.pop3_keep)) },
        )
        FilterChip(
            rule.keep == Pop3Keep.AFTER_FETCH, { onChange(rule.copy(keep = Pop3Keep.AFTER_FETCH)) },
            { Text(stringResource(R.string.pop3_after_fetch)) },
        )
        FilterChip(
            rule.keep == Pop3Keep.AFTER_DAYS, { onChange(rule.copy(keep = Pop3Keep.AFTER_DAYS)) },
            { Text(pluralStringResource(R.plurals.pop3_after_days, rule.days, rule.days)) },
        )
    }
    if (rule.keep == Pop3Keep.AFTER_DAYS) {
        val wrong = daysText.trim().toIntOrNull()?.takeIf { it in 1..365 } == null
        OutlinedTextField(
            value = daysText,
            onValueChange = { onDaysText(it.filterNot { char -> char == '\n' || char == '\r' }) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.pop3_days)) },
            supportingText = if (wrong) ({ Text(stringResource(R.string.pop3_days_error)) }) else null,
            isError = wrong,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        )
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            rule.withLocal, role = Role.Switch, onValueChange = { onChange(rule.copy(withLocal = it)) },
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.pop3_with_local), Modifier.weight(1f))
        Switch(rule.withLocal, null)
    }
    if (rule.keep != Pop3Keep.KEEP || rule.withLocal) ServerWarning()
    if (saved != null) {
        if (rule.soonerThan(saved)) Hint(stringResource(R.string.pop3_sooner))
        if (rule.withLocal && !saved.withLocal) Hint(stringResource(R.string.pop3_with_local_change))
    }
}

/** Icon, frame and text, so that the colour is not the only sign. */
@Composable
private fun ServerWarning() {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.errorContainer, RoundedCornerShape(8.dp))
            .border(2.dp, colors.error, RoundedCornerShape(8.dp))
            .padding(12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(PrudiiIcons.Warning), null, tint = colors.error)
        Text(stringResource(R.string.pop3_warning), Modifier.weight(1f), color = colors.onErrorContainer)
    }
}

private fun Pop3Keep.rank() = when (this) {
    Pop3Keep.KEEP -> 0
    Pop3Keep.AFTER_DAYS -> 1
    Pop3Keep.AFTER_FETCH -> 2
}

/** True if mails already fetched may be due now that were not under [saved]. */
internal fun Pop3Rule.soonerThan(saved: Pop3Rule): Boolean =
    keep.rank() > saved.keep.rank() || (keep == Pop3Keep.AFTER_DAYS && saved.keep == Pop3Keep.AFTER_DAYS && days < saved.days)
