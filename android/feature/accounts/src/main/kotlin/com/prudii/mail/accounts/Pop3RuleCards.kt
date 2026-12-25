package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.Option
import com.prudii.mail.ui.OptionList
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.Unfold

private fun daysOk(text: String) = text.trim().toIntOrNull()?.let { it in 1..365 } == true

/** True if the rule differs from the stored one and, with days, the typed number is valid: only then there is something to save. */
internal fun ruleSavable(rule: Pop3Rule, daysText: String, saved: Pop3Rule): Boolean =
    rule != saved && (rule.keep != Pop3Keep.AFTER_DAYS || daysOk(daysText))

/**
 * What a POP3 fetch does with mail on the server, as cards of a settings page: the three ways, the days unfolding below
 * "after days", the switch for mails deleted here, the warning for rules that delete and the hints about what is already
 * fetched. Nothing is stored here. The setup keeps [Pop3RulePane].
 */
@Composable
internal fun Pop3RuleCards(
    rule: Pop3Rule,
    onChange: (Pop3Rule) -> Unit,
    saved: Pop3Rule,
    daysText: String,
    onDaysText: (String) -> Unit,
) {
    val options = listOf(
        Option(Pop3Keep.KEEP, stringResource(R.string.pop3_keep)),
        Option(Pop3Keep.AFTER_FETCH, stringResource(R.string.pop3_after_fetch)),
        Option(Pop3Keep.AFTER_DAYS, pluralStringResource(R.plurals.pop3_after_days, rule.days, rule.days)),
    )
    Column {
        RowCard {
            OptionList(options, rule.keep) { onChange(rule.copy(keep = it)) }
            unfold(rule.keep == Pop3Keep.AFTER_DAYS) {
                block {
                    val wrong = !daysOk(daysText)
                    OutlinedTextField(
                        value = daysText,
                        onValueChange = { onDaysText(it.filterNot { char -> char == '\n' || char == '\r' }) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.pop3_days)) },
                        supportingText = { Text(stringResource(if (wrong) R.string.pop3_days_error else R.string.pop3_days_help)) },
                        isError = wrong,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        RowCard {
            switchRow(stringResource(R.string.pop3_with_local), null, rule.withLocal) { onChange(rule.copy(withLocal = it)) }
        }
        Unfold(rule.keep != Pop3Keep.KEEP || rule.withLocal) {
            Column {
                Spacer(Modifier.height(12.dp))
                NoteCard(
                    NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.pop3_warning),
                    Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        Unfold(rule.soonerThan(saved)) {
            Column {
                Spacer(Modifier.height(12.dp))
                NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Timer, null, stringResource(R.string.pop3_sooner))
            }
        }
        Unfold(rule.withLocal && !saved.withLocal) {
            Column {
                Spacer(Modifier.height(12.dp))
                NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Timer, null, stringResource(R.string.pop3_with_local_change))
            }
        }
    }
}
