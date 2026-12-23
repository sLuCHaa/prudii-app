package com.prudii.mail.accounts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Only shown while there is no account. */
@Composable
internal fun WelcomePage(model: SetupViewModel) {
    SetupScaffold(
        title = null,
        step = null,
        onBack = null,
        foot = {
            Button({ model.next() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.add_account))
            }
        },
    ) {
        Text(
            stringResource(R.string.welcome_title),
            Modifier.padding(top = 24.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyLarge)
        Hint(stringResource(R.string.welcome_privacy))
    }
}
