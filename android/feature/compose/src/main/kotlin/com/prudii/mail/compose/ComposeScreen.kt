package com.prudii.mail.compose

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.FileState
import com.prudii.mail.ui.PrudiiIcons
import java.util.Date

/** The text column is not wider than this, so that lines stay readable on a large window. */
internal val MAX_TEXT_WIDTH = 840.dp

/** The screen of one draft. [onClosed] says why it ends; the caller leaves the screen and tells the user. */
@Composable
fun ComposeScreen(model: ComposeViewModel, onClosed: (ComposeClosed) -> Unit, modifier: Modifier = Modifier) {
    val ui by model.ui.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.closing.collect(onClosed) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.onStop() }
    BackHandler { model.close() }
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides).imePadding()) {
            val shown = ui as? ComposeUi.Editing
            TopBar(model, shown)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (shown != null) Form(model, shown)
        }
    }
}

@Composable
private fun TopBar(model: ComposeViewModel, ui: ComposeUi.Editing?) {
    var menu by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::close) { Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_close)) }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.compose_title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val at = ui?.savedAt
            if (at != null) {
                val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(at))
                Text(
                    stringResource(R.string.compose_saved, time),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach(model::addFile) }
        IconButton({ picker.launch(arrayOf("*/*")) }, enabled = ui != null) {
            Icon(painterResource(PrudiiIcons.Attachment), stringResource(R.string.compose_attach))
        }
        // Task 14 turns sending on.
        FilledIconButton({}, enabled = false) { Icon(painterResource(PrudiiIcons.Sent), stringResource(R.string.compose_send)) }
        Box {
            IconButton({ menu = true }, enabled = ui != null) { Icon(painterResource(PrudiiIcons.More), stringResource(R.string.compose_more)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.compose_discard)) },
                    onClick = {
                        menu = false
                        asking = true
                    },
                )
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.compose_discard_title)) },
            text = { Text(stringResource(R.string.compose_discard_text)) },
            confirmButton = {
                TextButton({
                    asking = false
                    model.discard()
                }) { Text(stringResource(R.string.compose_discard_yes)) }
            },
            dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.compose_cancel)) } },
        )
    }
}

@Composable
private fun Form(model: ComposeViewModel, ui: ComposeUi.Editing) {
    val form = ui.form
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = MAX_TEXT_WIDTH).fillMaxWidth().padding(bottom = 72.dp)) {
                FromRow(ui, model::setAccount)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.Top) {
                    Recipients(ComposeField.TO, stringResource(R.string.compose_to), form.to, ui.focus, model, model::setTo, Modifier.weight(1f))
                    if (!form.showCopies) {
                        TextButton(model::showCopies, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.compose_cc_bcc)) }
                    }
                }
                if (form.showCopies) {
                    Recipients(ComposeField.CC, stringResource(R.string.compose_cc), form.cc, ui.focus, model, model::setCc, Modifier.fillMaxWidth())
                    Recipients(ComposeField.BCC, stringResource(R.string.compose_bcc), form.bcc, ui.focus, model, model::setBcc, Modifier.fillMaxWidth())
                }
                Field(ComposeField.SUBJECT, stringResource(R.string.compose_subject), form.subject, ui.focus, model, model::setSubject, Modifier.fillMaxWidth())
                Field(
                    ComposeField.BODY, stringResource(R.string.compose_body), form.body, ui.focus, model, model::setBody,
                    Modifier.fillMaxWidth().heightIn(min = 240.dp), singleLine = false,
                )
                for (file in ui.files) FileRow(file, model)
            }
        }
        ui.notice?.let { NoticeBar(it, model::dismissNotice, Modifier.align(Alignment.BottomCenter).padding(16.dp)) }
    }
}

@Composable
private fun Recipients(
    field: ComposeField,
    label: String,
    value: TextFieldValue,
    focus: ComposeField?,
    model: ComposeViewModel,
    onChange: (TextFieldValue) -> Unit,
    modifier: Modifier,
) {
    RecipientField(
        label = label, value = value.text, onValueChange = { onChange(TextFieldValue(it)) }, suggest = model::suggest,
        tag = "field-${field.name}", modifier = modifier, focusOnStart = focus == field, onFocused = { model.focused(field) },
    )
}

@Composable
private fun Field(
    field: ComposeField,
    label: String,
    value: TextFieldValue,
    focus: ComposeField?,
    model: ComposeViewModel,
    onChange: (TextFieldValue) -> Unit,
    modifier: Modifier,
    singleLine: Boolean = true,
    email: Boolean = false,
) {
    // The field keeps what is typed in its own state: the IME and the model must not fight over the cursor.
    var local by remember { mutableStateOf(value) }
    val requester = remember { FocusRequester() }
    // After a turn of the screen the field that had the focus gets it back.
    LaunchedEffect(Unit) { if (focus == field) runCatching { requester.requestFocus() } }
    TextField(
        value = local,
        onValueChange = {
            local = it
            onChange(it)
        },
        modifier = modifier.testTag("field-${field.name}").focusRequester(requester).onFocusChanged { if (it.isFocused) model.focused(field) },
        label = { Text(label) },
        singleLine = singleLine,
        keyboardOptions = if (email) KeyboardOptions(keyboardType = KeyboardType.Email) else KeyboardOptions.Default,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun FromRow(ui: ComposeUi.Editing, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val chosen = ui.accounts.firstOrNull { it.id == ui.form.accountId }
    val pick = stringResource(R.string.compose_from_pick)
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = pick
                    chosen?.let { stateDescription = it.address }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.compose_from), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (chosen != null) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(chosen.color)))
                Text(chosen.address, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(PrudiiIcons.CaretDown), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            for (account in ui.accounts) {
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(account.color)))
                            Column {
                                Text(account.title)
                                if (account.title != account.address) Text(account.address, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    enabled = account.canSend,
                    onClick = {
                        open = false
                        onPick(account.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun FileRow(file: DraftFileEntity, model: ComposeViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(PrudiiIcons.Attachment), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val note = when {
                file.state == FileState.LOADING -> stringResource(R.string.compose_file_loading)
                file.state == FileState.FAILED -> stringResource(R.string.compose_file_failed)
                file.locationRemoved -> stringResource(R.string.compose_location_removed)
                else -> sizeText(if (file.useOriginal) file.originalBytes ?: file.bytes else file.bytes)
            }
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (file.originalFile != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(file.useOriginal, { model.useOriginal(file.id, it) })
                    Text(stringResource(R.string.compose_original), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        IconButton({ model.removeFile(file.id) }) {
            Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_remove_file, file.name))
        }
    }
}

private fun sizeText(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1 shl 10 -> "${bytes shr 10} KB"
    else -> "$bytes B"
}

@Composable
private fun NoticeBar(notice: ComposeNotice, onDismiss: () -> Unit, modifier: Modifier) {
    val text = stringResource(
        when (notice) {
            ComposeNotice.SAVE_FAILED -> R.string.compose_notice_save
            ComposeNotice.DISCARD_FAILED -> R.string.compose_notice_discard
            ComposeNotice.TOO_LARGE -> R.string.compose_notice_large
            ComposeNotice.NO_SPACE -> R.string.compose_notice_space
            ComposeNotice.UNREADABLE -> R.string.compose_notice_unreadable
        },
    )
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 12.dp))
            TextButton(onDismiss) { Text(stringResource(R.string.compose_dismiss), color = MaterialTheme.colorScheme.inversePrimary) }
        }
    }
}
