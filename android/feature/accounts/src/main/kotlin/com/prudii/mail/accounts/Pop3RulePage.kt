package com.prudii.mail.accounts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** What happens to mail on the server after a fetch. The rule is saved with the account. */
@Composable
internal fun Pop3RulePage(state: SetupState, model: SetupViewModel, onBack: () -> Unit) {
    val rule = state.form.pop3Rule
    SetupScaffold(
        title = null,
        step = SetupPage.POP3_RULE.step(),
        onBack = onBack,
        foot = {
            Button({ model.next() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.next))
            }
        },
    ) {
        Banners(state)
        Pop3RulePane(
            rule = rule,
            onChange = { changed ->
                if (changed.keep != rule.keep) model.setKeep(changed.keep)
                if (changed.withLocal != rule.withLocal) model.setWithLocal(changed.withLocal)
            },
            daysText = state.form.daysText,
            onDaysText = model::setDays,
        )
    }
}
