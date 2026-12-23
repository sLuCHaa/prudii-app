package com.prudii.mail.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.backup.BackupException
import com.prudii.mail.data.backup.ImportPreview
import com.prudii.mail.data.backup.ImportProgress
import com.prudii.mail.data.backup.ImportResult
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.backup.Note
import com.prudii.mail.data.backup.Skipped
import java.io.File

/** Where the copy of the chosen backup lives while the import runs; always deleted afterwards. */
internal const val IMPORT_CACHE_NAME = "import.zip"

/** Removes the copy of a backup that a stopped run left in the cache. */
fun clearImportCache(context: android.content.Context) {
    File(context.cacheDir, IMPORT_CACHE_NAME).delete()
}

@Composable
fun ImportRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by model.import.collectAsStateWithLifecycle()
    val progress by model.importProgress.collectAsStateWithLifecycle()
    val accounts by model.state.collectAsStateWithLifecycle()
    val titles = accounts?.accounts.orEmpty().associate { it.id to it.title.ifBlank { it.address } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) model.chooseBackup(File(context.cacheDir, IMPORT_CACHE_NAME)) { context.contentResolver.openInputStream(uri) }
    }
    var asking by remember { mutableStateOf(false) }
    val leave = {
        model.cancelImport()
        onBack()
    }
    // While accounts are taken over, back asks first.
    BackHandler { if (ui is ImportUi.Applying) asking = true else leave() }
    ImportPage(
        ui = ui, progress = progress, titles = titles,
        onChoose = { picker.launch(arrayOf("application/zip", "application/octet-stream")) },
        onPassphrase = model::submitPassphrase, onApply = model::applyImport, onSignIn = model::signInImported,
        onBack = { if (ui is ImportUi.Applying) asking = true else leave() },
        onClose = { model.cancelImport() },
        modifier = modifier,
    )
    if (asking && ui is ImportUi.Applying) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.import_stop_title)) },
            text = { Text(stringResource(R.string.import_stop_text)) },
            confirmButton = { TextButton({ asking = false; leave() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.import_stop)) } },
            dismissButton = { TextButton({ asking = false }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.import_go_on)) } },
        )
    }
}

/** Choose the file, passphrase, preview with a choice, progress, result. [titles] names accounts on the phone by ID. */
@Composable
internal fun ImportPage(
    ui: ImportUi,
    progress: ImportProgress?,
    titles: Map<String, String>,
    onChoose: () -> Unit,
    onPassphrase: (CharArray) -> Unit,
    onApply: (ImportSelection) -> Unit,
    onSignIn: (String) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(stringResource(R.string.import_title), onBack, modifier) {
        when (ui) {
            ImportUi.Start -> {
                Text(stringResource(R.string.import_intro), style = MaterialTheme.typography.bodyMedium)
                Button(onChoose, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.import_choose)) }
            }
            ImportUi.Reading -> Text(stringResource(R.string.import_reading), style = MaterialTheme.typography.bodyMedium)
            is ImportUi.Password -> PassphraseStep(ui.wrong, onPassphrase)
            is ImportUi.Preview -> PreviewStep(ui.preview, onApply)
            ImportUi.Applying -> {
                Text(stringResource(R.string.import_applying), style = MaterialTheme.typography.titleMedium)
                val shown = progress
                if (shown != null && shown.total > 0) {
                    LinearProgressIndicator(progress = { shown.done.toFloat() / shown.total }, Modifier.fillMaxWidth())
                    Text(stringResource(R.string.import_progress, shown.done, shown.total), style = MaterialTheme.typography.bodyMedium)
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            is ImportUi.Done -> DoneStep(ui.result, titles, onSignIn, onClose)
            is ImportUi.Failed -> {
                Text(stringResource(failedText(ui.kind)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClose, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.import_again)) }
            }
        }
    }
}

private fun failedText(kind: BackupException.Kind?) = when (kind) {
    BackupException.Kind.NOT_A_BACKUP -> R.string.import_failed_not_a_backup
    BackupException.Kind.NEWER -> R.string.import_failed_newer
    BackupException.Kind.TOO_BIG -> R.string.import_failed_too_big
    BackupException.Kind.UNSAFE -> R.string.import_failed_unsafe
    BackupException.Kind.DAMAGED -> R.string.import_failed_damaged
    else -> R.string.import_failed
}

@Composable
private fun PassphraseStep(wrong: Boolean, onPassphrase: (CharArray) -> Unit) {
    // Not rememberSaveable: the passphrase is not written into any saved state.
    var text by remember { mutableStateOf("") }
    Text(stringResource(R.string.import_password_text), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = text, onValueChange = { text = it }, label = { Text(stringResource(R.string.import_password_label)) },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        isError = wrong,
        supportingText = if (wrong) ({ Text(stringResource(R.string.import_password_wrong)) }) else null,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        { onPassphrase(text.toCharArray()); text = "" },
        Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = text.isNotEmpty(),
    ) { Text(stringResource(R.string.import_continue)) }
}

@Composable
private fun PreviewStep(preview: ImportPreview, onApply: (ImportSelection) -> Unit) {
    var chosen by remember(preview) { mutableStateOf(preview.accounts.filter { !it.alreadyHere }.map { it.id }.toSet()) }
    val anyPop3 = preview.accounts.any { it.pop3Mails > 0 }
    var withMails by remember(preview) { mutableStateOf(anyPop3) }
    Text(stringResource(R.string.import_created, preview.createdAt.take(10)), style = MaterialTheme.typography.bodyMedium)
    SectionTitle(stringResource(R.string.import_accounts))
    for (account in preview.accounts) {
        val on = account.id in chosen
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(
                value = on, enabled = !account.alreadyHere, role = Role.Checkbox,
                onValueChange = { chosen = if (it) chosen + account.id else chosen - account.id },
            ),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(on, null, enabled = !account.alreadyHere)
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(account.displayName.ifBlank { account.address }, style = MaterialTheme.typography.titleMedium)
                if (account.displayName.isNotBlank()) Text(account.address, style = MaterialTheme.typography.bodyMedium)
                for (server in listOfNotNull(account.incoming, account.outgoing)) {
                    Text(
                        "${server.protocol}: ${server.host}:${server.port}", // technical names, not translated
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val detail = buildList {
                    if (account.alreadyHere) add(stringResource(R.string.import_already_here))
                    if (account.needsSignIn) add(stringResource(R.string.import_needs_sign_in))
                    if (account.pop3Mails > 0) add(pluralStringResource(R.plurals.import_mails, account.pop3Mails, account.pop3Mails))
                    for (note in account.notes) add(stringResource(noteText(note)))
                }
                for (line in detail) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (anyPop3) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = withMails, role = Role.Switch, onValueChange = { withMails = it }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_pop3_switch), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(withMails, null)
        }
    }
    if (preview.skipped.isNotEmpty()) {
        SectionTitle(stringResource(R.string.import_not_taken))
        val names = preview.skipped.sortedBy { it.ordinal }.map { text(it) }
        Text(names.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
    }
    Button(
        { onApply(ImportSelection(chosen, withMails && anyPop3)) },
        Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = chosen.isNotEmpty(),
    ) { Text(stringResource(R.string.import_start)) }
}

@Composable
private fun text(skipped: Skipped): String = stringResource(
    when (skipped) {
        Skipped.MAILS -> R.string.import_skipped_mails
        Skipped.DRAFTS -> R.string.import_skipped_drafts
        Skipped.RULES -> R.string.import_skipped_rules
        Skipped.TASKS -> R.string.import_skipped_tasks
        Skipped.CALENDAR -> R.string.import_skipped_calendar
        Skipped.SETTINGS -> R.string.import_skipped_settings
        Skipped.ATTACHMENTS -> R.string.import_skipped_attachments
    },
)

private fun noteText(note: Note) = when (note) {
    Note.POP3_DELETE_OFF -> R.string.import_note_pop3_delete_off
}

@Composable
private fun DoneStep(result: ImportResult, titles: Map<String, String>, onSignIn: (String) -> Unit, onClose: () -> Unit) {
    Text(stringResource(R.string.import_done), style = MaterialTheme.typography.titleMedium)
    Text(pluralStringResource(R.plurals.import_done_accounts, result.imported.size, result.imported.size), style = MaterialTheme.typography.bodyMedium)
    if (result.pop3Mails > 0) {
        Text(pluralStringResource(R.plurals.import_done_mails, result.pop3Mails, result.pop3Mails), style = MaterialTheme.typography.bodyMedium)
    }
    if (result.skipped > 0) {
        Text(pluralStringResource(R.plurals.import_done_skipped, result.skipped, result.skipped), style = MaterialTheme.typography.bodyMedium)
    }
    if (result.failed.isNotEmpty()) {
        Text(
            pluralStringResource(R.plurals.import_done_failed, result.failed.size, result.failed.size),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
    }
    if (result.needSignIn.isNotEmpty()) {
        SectionTitle(stringResource(R.string.import_sign_in_title))
        for (id in result.needSignIn) {
            val name = titles[id].orEmpty()
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Button({ onSignIn(id) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.import_sign_in)) }
            }
        }
    }
    OutlinedButton(onClose, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.import_close)) }
}
