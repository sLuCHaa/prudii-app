package com.prudii.mail.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.ProviderPreset
import com.prudii.mail.data.ProviderPresets

/** The six providers, and the manual setup below the list, out of the scroll. */
@Composable
internal fun ProviderPage(state: SetupState, model: SetupViewModel, onBack: () -> Unit) {
    SetupScaffold(
        title = stringResource(R.string.provider_title),
        step = SetupPage.PROVIDER.step(),
        onBack = onBack,
        foot = {
            OutlinedButton({ model.choose(CUSTOM_PRESET) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.provider_manual))
                    Text(stringResource(R.string.provider_manual_note), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    ) {
        state.notice?.let { NoticeBanner(it) }
        ProviderPresets.all.forEach { preset -> ProviderRow(preset) { model.choose(preset.id) } }
    }
}

@Composable
private fun ProviderRow(preset: ProviderPreset, onClick: () -> Unit) {
    val note = when (preset.id) {
        "google" -> R.string.provider_google
        "microsoft" -> R.string.provider_microsoft
        "apple" -> R.string.provider_apple
        "fastmail" -> R.string.provider_fastmail
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderBadge(preset)
        Column(Modifier.weight(1f)) {
            Text(preset.name, style = MaterialTheme.typography.titleMedium)
            if (note != null) Hint(stringResource(note))
        }
    }
}
