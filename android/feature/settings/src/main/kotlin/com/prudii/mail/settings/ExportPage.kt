package com.prudii.mail.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.backup.MIN_PASSPHRASE_LENGTH
import com.prudii.mail.data.backup.isLongEnough
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExportRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by model.export.collectAsStateWithLifecycle()
    // Not rememberSaveable: the passphrase is not written into any saved state.
    var typed by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val chars = typed.toCharArray()
        typed = ""
        if (uri != null) model.createBackup(chars) { context.contentResolver.openOutputStream(uri, "wt") }
        else java.util.Arrays.fill(chars, '\u0000')
    }
    LaunchedEffect(model) { model.loadExport() }
    val leave = {
        model.closeExport()
        onBack()
    }
    BackHandler { leave() }
    ExportPage(
        ui = ui, passphrase = typed, onPassphrase = { typed = it },
        onCreate = { picker.launch("prudii-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()) + ".zip") },
        onBack = leave, onClose = { model.closeExport(); model.loadExport() },
        modifier = modifier,
    )
}

/** What the backup holds and what not, the passphrase twice, and the button that opens the system's file dialog. */
@Composable
internal fun ExportPage(
    ui: ExportUi,
    passphrase: String,
    onPassphrase: (String) -> Unit,
    onCreate: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsPane(stringResource(R.string.export_title), onBack, stringResource(R.string.settings_back), modifier) {
        when (ui) {
            is ExportUi.Start -> StartStep(ui.plan, passphrase, onPassphrase, onCreate)
            ExportUi.Writing -> RowCard {
                block {
                    Text(stringResource(R.string.export_writing), style = MaterialTheme.typography.titleSmall)
                    ProgressLine(null, Modifier.padding(top = 12.dp))
                }
            }
            is ExportUi.Done -> {
                NoteCard(
                    NoteKind.GOOD, PrudiiIcons.Protected, stringResource(R.string.export_done),
                    pluralStringResource(R.plurals.export_done_accounts, ui.count, ui.count) + "\n" + stringResource(R.string.export_hint),
                )
                Spacer(Modifier.height(18.dp))
                QuietButton(stringResource(R.string.import_close), onClose)
            }
            ExportUi.Failed -> {
                NoteCard(NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.export_failed))
                Spacer(Modifier.height(14.dp))
                QuietButton(stringResource(R.string.import_again), onClose, icon = PrudiiIcons.Reset)
            }
        }
    }
}

@Composable
private fun StartStep(plan: ExportPlan?, passphrase: String, onPassphrase: (String) -> Unit, onCreate: () -> Unit) {
    var again by remember { mutableStateOf("") }
    NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Protected, null, stringResource(R.string.export_intro))
    if (plan == null) return
    // The left-out accounts are named before the file is made.
    if (plan.left.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        NoteCard(
            NoteKind.NEUTRAL, PrudiiIcons.Warning, null,
            stringResource(R.string.export_left, plan.left.joinToString(", ") { it.title.ifBlank { it.address } }),
        )
    }
    if (plan.included.isEmpty()) {
        Spacer(Modifier.height(12.dp))
        NoteCard(NoteKind.NEUTRAL, PrudiiIcons.Warning, null, stringResource(R.string.export_none))
        return
    }
    SectionLabel(stringResource(R.string.export_included))
    RowCard {
        block {
            for (account in plan.included) {
                val name = account.title.ifBlank { account.address }
                Text(name, style = MaterialTheme.typography.bodyLarge)
                if (name != account.address) {
                    Text(account.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    val long = isLongEnough(passphrase.toCharArray())
    val differs = again.isNotEmpty() && again != passphrase
    Spacer(Modifier.height(14.dp))
    RowCard {
        block {
            OutlinedTextField(
                value = passphrase, onValueChange = onPassphrase, label = { Text(stringResource(R.string.export_pass_label)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                isError = passphrase.isNotEmpty() && !long,
                supportingText = { Text(stringResource(R.string.export_pass_short, MIN_PASSPHRASE_LENGTH)) },
                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = again, onValueChange = { again = it }, label = { Text(stringResource(R.string.export_pass_again)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                isError = differs,
                supportingText = if (differs) ({ Text(stringResource(R.string.export_pass_mismatch)) }) else null,
                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
    Spacer(Modifier.height(18.dp))
    MainButton(stringResource(R.string.export_create), onCreate, enabled = long && again == passphrase, icon = PrudiiIcons.Upload)
}
