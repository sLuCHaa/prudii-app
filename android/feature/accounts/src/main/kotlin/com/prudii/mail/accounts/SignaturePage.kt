package com.prudii.mail.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** The longest signature, in characters. */
const val SIGNATURE_LIMIT = 2000

/** The longest name for sending. */
const val SENDER_NAME_LIMIT = 100

/** What an account writes under a mail and in From. Name and signature never appear in logs. */
data class SenderDraft(
    val name: String = "",
    val signature: String = "",
    val onNew: Boolean = true,
    val onReply: Boolean = true,
) {
    override fun toString() = "SenderDraft(redacted)"
}

/** The signature as plain text, the name for sending and the two switches; every change is saved at once. */
@Composable
internal fun SignaturePage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier) {
    SetupScaffold(
        title = stringResource(R.string.signature_bar, account.title), step = null, onBack = { model.back() }, modifier = modifier,
    ) {
        val sender = state.sender ?: return@SetupScaffold
        Text(
            stringResource(R.string.signature_placement), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = sender.signature,
            onValueChange = model::setSignature,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.signature_title)) },
            supportingText = { Text(stringResource(R.string.signature_count, sender.signature.length, SIGNATURE_LIMIT)) },
            minLines = 4,
        )
        SwitchRow(stringResource(R.string.signature_on_new), sender.onNew, model::setSignatureOnNew)
        SwitchRow(stringResource(R.string.signature_on_reply), sender.onReply, model::setSignatureOnReply)
        OutlinedTextField(
            value = sender.name,
            onValueChange = model::setSenderName,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.signature_name)) },
            placeholder = { Text(account.address) },
            supportingText = { Text(stringResource(R.string.signature_name_hint)) },
            singleLine = true,
        )
    }
}

@Composable
private fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, onValueChange = onChange, role = Role.Switch)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) { Text(text, style = MaterialTheme.typography.titleMedium) }
        Switch(on, onCheckedChange = null)
    }
}
