package com.prudii.mail.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import com.prudii.mail.data.backup.SignaturePlan
import com.prudii.mail.data.backup.Skipped
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.breakable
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
        onSignatures = model::chooseSignatures, onApplySignatures = model::applySignatures,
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
    onSignatures: () -> Unit = {},
    onApplySignatures: (Set<String>) -> Unit = {},
) {
    SettingsPane(stringResource(R.string.import_title), onBack, stringResource(R.string.settings_back), modifier) {
        when (ui) {
            ImportUi.Start -> {
                NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Computer, null, stringResource(R.string.import_intro))
                Spacer(Modifier.height(14.dp))
                MainButton(stringResource(R.string.import_choose), onChoose, icon = PrudiiIcons.Download)
            }
            ImportUi.Reading -> RowCard {
                block {
                    Text(stringResource(R.string.import_reading), style = MaterialTheme.typography.titleSmall)
                    ProgressLine(null, Modifier.padding(top = 12.dp))
                }
            }
            is ImportUi.Password -> PassphraseStep(ui.wrong, onPassphrase)
            is ImportUi.Preview -> PreviewStep(ui.preview, onApply, onSignatures)
            is ImportUi.Signatures -> SignaturesStep(ui.plan, onApplySignatures, onClose)
            is ImportUi.SignaturesDone -> {
                NoteCard(
                    NoteKind.GOOD, PrudiiIcons.Protected, stringResource(R.string.import_done),
                    pluralStringResource(R.plurals.import_signatures_done, ui.count, ui.count),
                )
                Spacer(Modifier.height(18.dp))
                QuietButton(stringResource(R.string.import_close), onClose)
            }
            ImportUi.Applying -> RowCard {
                block {
                    val shown = progress
                    Text(stringResource(R.string.import_applying), style = MaterialTheme.typography.titleSmall)
                    if (shown != null && shown.total > 0) {
                        ProgressLine(shown.done.toFloat() / shown.total, Modifier.padding(top = 12.dp))
                        Text(
                            stringResource(R.string.import_progress, shown.done, shown.total), Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        ProgressLine(null, Modifier.padding(top = 12.dp))
                    }
                }
            }
            is ImportUi.Done -> DoneStep(ui.result, titles, onSignIn, onClose)
            is ImportUi.Failed -> {
                NoteCard(NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(failedText(ui.kind)))
                Spacer(Modifier.height(14.dp))
                QuietButton(stringResource(R.string.import_again), onClose, icon = PrudiiIcons.Reset)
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
    RowCard {
        block {
            Text(stringResource(R.string.import_password_text), Modifier.padding(bottom = 14.dp), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = text, onValueChange = { text = it }, label = { Text(stringResource(R.string.import_password_label)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                isError = wrong,
                supportingText = if (wrong) ({ Text(stringResource(R.string.import_password_wrong)) }) else null,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    MainButton(stringResource(R.string.import_continue), { onPassphrase(text.toCharArray()); text = "" }, enabled = text.isNotEmpty())
}

@Composable
private fun PreviewStep(preview: ImportPreview, onApply: (ImportSelection) -> Unit, onSignatures: () -> Unit) {
    var chosen by remember(preview) { mutableStateOf(preview.accounts.filter { !it.alreadyHere }.map { it.id }.toSet()) }
    val anyPop3 = preview.accounts.any { it.pop3Mails > 0 }
    var withMails by remember(preview) { mutableStateOf(anyPop3) }
    Hint(stringResource(R.string.import_created, preview.createdAt.take(10)), Modifier.padding(bottom = 4.dp))
    SectionLabel(stringResource(R.string.import_accounts))
    RowCard {
        for (account in preview.accounts) {
            val name = account.displayName.ifBlank { account.address }
            val detail = buildList {
                if (account.displayName.isNotBlank()) add(account.address)
                for (server in listOfNotNull(account.incoming, account.outgoing)) {
                    add("${server.protocol}: " + "${server.host}:${server.port}".breakable()) // technical names, not translated
                }
                if (account.needsSignIn) add(stringResource(R.string.import_needs_sign_in))
                if (account.pop3Mails > 0) add(pluralStringResource(R.plurals.import_mails, account.pop3Mails, account.pop3Mails))
                for (note in account.notes) add(stringResource(noteText(note)))
            }
            checkRow(
                name, detail.joinToString("\n").ifEmpty { null }, account.id in chosen, enabled = !account.alreadyHere,
                leading = { AccountCircle(name, MaterialTheme.colorScheme.primary.toArgb(), 40.dp) },
                tag = if (account.alreadyHere) stringResource(R.string.import_already_here) else null,
            ) { chosen = if (it) chosen + account.id else chosen - account.id }
        }
    }
    if (anyPop3) {
        Spacer(Modifier.height(12.dp))
        RowCard { switchRow(stringResource(R.string.import_pop3_switch), null, withMails) { withMails = it } }
    }
    if (preview.skipped.isNotEmpty()) {
        SectionLabel(stringResource(R.string.import_not_taken))
        val names = preview.skipped.sortedBy { it.ordinal }.map { text(it) }
        RowCard {
            block {
                Text(
                    names.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Spacer(Modifier.height(18.dp))
    MainButton(stringResource(R.string.import_start), { onApply(ImportSelection(chosen, withMails && anyPop3)) }, enabled = chosen.isNotEmpty())
    if (preview.signaturesFound) {
        Spacer(Modifier.height(10.dp))
        QuietButton(stringResource(R.string.import_signatures_only), onSignatures)
    }
}

/** "Signatures only": the accounts that would get one. A signature that is there already is replaced only if ticked. */
@Composable
private fun SignaturesStep(plan: SignaturePlan, onApply: (Set<String>) -> Unit, onClose: () -> Unit) {
    var chosen by remember(plan) { mutableStateOf(plan.targets.filter { !it.replaces }.map { it.accountId }.toSet()) }
    Hint(stringResource(R.string.import_signatures_text), Modifier.padding(bottom = 4.dp))
    if (plan.targets.isEmpty()) {
        NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Warning, null, stringResource(R.string.import_signatures_none))
    } else {
        SectionLabel(stringResource(R.string.import_signatures_accounts))
        RowCard {
            for (target in plan.targets) {
                val name = target.title
                checkRow(
                    name, if (name != target.address) target.address else null, target.accountId in chosen,
                    leading = { AccountCircle(name, MaterialTheme.colorScheme.primary.toArgb(), 40.dp) },
                    tag = if (target.replaces) stringResource(R.string.import_signatures_replaces) else null,
                ) { chosen = if (it) chosen + target.accountId else chosen - target.accountId }
            }
        }
    }
    if (plan.unmatched.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        NoteCard(
            NoteKind.NEUTRAL, PrudiiIcons.Warning, null,
            stringResource(R.string.import_signatures_unmatched, plan.unmatched.joinToString(", ")),
        )
    }
    Spacer(Modifier.height(18.dp))
    MainButton(stringResource(R.string.import_signatures_apply), { onApply(chosen) }, enabled = chosen.isNotEmpty())
    Spacer(Modifier.height(10.dp))
    QuietButton(stringResource(R.string.import_stop), onClose)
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
    val lines = buildList {
        add(pluralStringResource(R.plurals.import_done_accounts, result.imported.size, result.imported.size))
        if (result.pop3Mails > 0) add(pluralStringResource(R.plurals.import_done_mails, result.pop3Mails, result.pop3Mails))
        if (result.skipped > 0) add(pluralStringResource(R.plurals.import_done_skipped, result.skipped, result.skipped))
    }
    NoteCard(NoteKind.GOOD, PrudiiIcons.Protected, stringResource(R.string.import_done), lines.joinToString("\n"))
    if (result.failed.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        NoteCard(
            NoteKind.BAD, PrudiiIcons.Warning, null,
            pluralStringResource(R.plurals.import_done_failed, result.failed.size, result.failed.size),
        )
    }
    if (result.needSignIn.isNotEmpty()) {
        SectionLabel(stringResource(R.string.import_sign_in_title))
        RowCard {
            for (id in result.needSignIn) {
                val name = titles[id].orEmpty()
                row(
                    name, null, leading = { AccountCircle(name, MaterialTheme.colorScheme.primary.toArgb(), 40.dp) },
                    trailing = { Text(stringResource(R.string.import_sign_in), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge) },
                ) { onSignIn(id) }
            }
        }
    }
    Spacer(Modifier.height(18.dp))
    QuietButton(stringResource(R.string.import_close), onClose)
}
