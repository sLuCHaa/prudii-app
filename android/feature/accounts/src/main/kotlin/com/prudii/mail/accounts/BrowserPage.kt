package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.SignInWay

/**
 * While the browser is open, or after it came back without a sign-in. The button opens it again;
 * the old attempt ends first ([onReopen]).
 */
@Composable
internal fun BrowserPage(state: SetupState, onReopen: () -> Unit, onBack: () -> Unit) {
    val preset = state.form.preset
    val problem = state.problem
    SetupScaffold(
        title = preset?.name,
        step = SetupPage.BROWSER.step(),
        onBack = onBack,
        foot = {
            Button(onReopen, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.browser_reopen))
            }
            Text(
                stringResource(
                    if (preset?.signIn == SignInWay.GOOGLE) R.string.browser_return_google else R.string.browser_return,
                ),
                Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        },
    ) {
        if (problem != null) {
            ProblemWithLink(problem.problem(preset, state.form.kind))
        } else {
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                preset?.let { ProviderBadge(it) }
                Text(
                    stringResource(R.string.browser_wait_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Text(stringResource(R.string.browser_wait_text), textAlign = TextAlign.Center)
                Box(Modifier.padding(top = 8.dp)) { CircularProgressIndicator() }
            }
        }
    }
}
