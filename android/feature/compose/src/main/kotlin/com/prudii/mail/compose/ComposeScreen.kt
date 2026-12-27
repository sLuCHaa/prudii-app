package com.prudii.mail.compose

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.MutableState
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import com.prudii.mail.rules.MailFit
import com.prudii.mail.rules.hasSignatureDivider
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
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
fun ComposeScreen(
    model: ComposeViewModel,
    onClosed: (ComposeClosed) -> Unit,
    modifier: Modifier = Modifier,
    /** The hint "no outgoing server" leads to the page of this account. */
    onOpenAccount: (accountId: String) -> Unit = {},
) {
    val ui by model.ui.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.closing.collect(onClosed) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.onStop() }
    BackHandler { model.close() }
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val focus = LocalFocusManager.current
    val sending = (ui as? ComposeUi.Editing)?.sending == true
    // The keyboard goes away while the mail is queued: nothing can be typed that would not be sent.
    LaunchedEffect(sending) { if (sending) focus.clearFocus(force = true) }
    Surface(
        modifier.fillMaxSize().onPreviewKeyEvent { event ->
            val send = event.type == KeyEventType.KeyDown && event.isCtrlPressed && (event.key == Key.Enter || event.key == Key.NumPadEnter)
            if (send) model.send()
            send
        },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides).imePadding()) {
            val shown = ui as? ComposeUi.Editing
            TopBar(model, shown)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (shown != null) Form(model, shown, onOpenAccount)
        }
    }
}

@Composable
private fun TopBar(model: ComposeViewModel, ui: ComposeUi.Editing?) {
    var menu by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::close) { Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_close)) }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            val title = when (ui?.kind) {
                com.prudii.mail.data.db.DraftKind.REPLY, com.prudii.mail.data.db.DraftKind.REPLY_ALL -> R.string.compose_title_reply
                com.prudii.mail.data.db.DraftKind.FORWARD -> R.string.compose_title_forward
                else -> R.string.compose_title
            }
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val at = ui?.savedAt
            if (at != null) {
                val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(at))
                Text(
                    stringResource(R.string.compose_saved, time),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach(model::addFile) }
        val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> uris.forEach(model::addFile) }
        IconButton({ sheet = true }, enabled = ui != null && !ui.sending) {
            Icon(painterResource(PrudiiIcons.Attachment), stringResource(R.string.compose_attach))
        }
        if (sheet) {
            AttachSheet(
                onPhoto = { sheet = false; media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                onFile = { sheet = false; documents.launch(arrayOf("*/*")) },
                onDismiss = { sheet = false },
            )
        }
        val sendingText = stringResource(R.string.compose_sending_state)
        FilledIconButton(
            { model.send() },
            Modifier.testTag("send").semantics { if (ui?.sending == true) stateDescription = sendingText },
            enabled = ui != null && !ui.sending,
        ) { Icon(painterResource(PrudiiIcons.Sent), stringResource(R.string.compose_send)) }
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
    if (ui?.askAttachment == true) {
        AlertDialog(
            onDismissRequest = model::dismissAsk,
            title = { Text(stringResource(R.string.compose_ask_title)) },
            text = { Text(stringResource(R.string.compose_ask_text)) },
            confirmButton = { TextButton({ model.send(withoutAttachment = true) }) { Text(stringResource(R.string.compose_ask_send)) } },
            dismissButton = {
                TextButton({
                    model.dismissAsk()
                    sheet = true
                }) { Text(stringResource(R.string.compose_ask_attach)) }
            },
        )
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
private fun Form(model: ComposeViewModel, ui: ComposeUi.Editing, onOpenAccount: (String) -> Unit) {
    val form = ui.form
    // The message keeps what is typed in its own state: the IME and the model must not fight over the cursor.
    val body = remember { mutableStateOf(form.body) }
    val bodyFocus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = MAX_TEXT_WIDTH).fillMaxWidth().padding(bottom = 72.dp)) {
                Column(Modifier.fillMaxWidth().testTag("compose_head")) {
                    FromRow(ui, model::setAccount)
                    Recipients(
                        ComposeField.TO, stringResource(R.string.compose_to), form.to, ui.focus, model, model::setTo, Modifier.fillMaxWidth(), ui.sending,
                        trailing = if (form.showCopies) null else ({
                            TextButton(model::showCopies) { Text(stringResource(R.string.compose_cc_bcc)) }
                        }),
                    )
                    if (form.showCopies) {
                        Recipients(ComposeField.CC, stringResource(R.string.compose_cc), form.cc, ui.focus, model, model::setCc, Modifier.fillMaxWidth(), ui.sending)
                        Recipients(ComposeField.BCC, stringResource(R.string.compose_bcc), form.bcc, ui.focus, model, model::setBcc, Modifier.fillMaxWidth(), ui.sending)
                    }
                    Field(ComposeField.SUBJECT, stringResource(R.string.compose_subject), form.subject, ui.focus, model, model::setSubject, Modifier.fillMaxWidth(), readOnly = ui.sending)
                }
                BodyField(
                    ComposeField.BODY, stringResource(R.string.compose_body), body, ui.focus, model, model::setBody, bodyFocus, readOnly = ui.sending,
                )
                ui.signatureHtml?.let { html ->
                    if (!hasSignatureDivider(html)) SignatureDivider()
                    SignatureBlock(html, model::removeSignature, ui.sending)
                }
                for (file in ui.files) FileRow(file, model)
                for (file in ui.pending) PendingRow(file, model)
                if (ui.files.isNotEmpty()) FilesTotal(ui.files)
                ui.quote?.let { Quote(it) }
                // The free space under everything: a tap puts the cursor at the end of the message.
                Box(
                    Modifier.fillMaxWidth().height(160.dp).testTag("tap_below").clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                    ) {
                        body.value = body.value.copy(selection = TextRange(body.value.text.length))
                        model.setBody(body.value)
                        runCatching { bodyFocus.requestFocus() }
                    },
                )
            }
        }
        val blocker = ui.blocker
        if (blocker != null) {
            BlockerBar(blocker, { onOpenAccount(ui.form.accountId) }, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        } else {
            ui.notice?.let { NoticeBar(it, model::dismissNotice, Modifier.align(Alignment.BottomCenter).padding(16.dp)) }
        }
        // While the mail is queued a touch changes nothing.
        if (ui.sending) Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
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
    readOnly: Boolean,
    trailing: (@Composable () -> Unit)? = null,
) {
    RecipientField(
        label = label, value = value.text, onValueChange = { onChange(TextFieldValue(it)) }, suggest = model::suggest,
        tag = "field-${field.name}", modifier = modifier, focusOnStart = focus == field, onFocused = { model.focused(field) },
        readOnly = readOnly, trailing = trailing,
    )
}

/**
 * One line of the head: the name on the left (always there, also when the field is filled), the content, and a line underneath.
 * The line is 1 dp, 16 dp indented; under the [last] line it spans the whole width. With the focus, name and line take the accent
 * and the line is 2 dp. The lines of the head lie on one ground, the message on the page's.
 */
@Composable
internal fun HeaderLine(
    label: String,
    focused: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(colors.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.Top) {
            Text(
                label, Modifier.widthIn(min = 68.dp).padding(top = 16.dp, end = 12.dp), style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium, color = if (focused) colors.primary else colors.onSurfaceVariant,
            )
            content()
        }
        Box(
            Modifier.fillMaxWidth().padding(start = if (last) 0.dp else 16.dp).height(if (focused) 2.dp else 1.dp)
                .background(if (focused) colors.primary else colors.outlineVariant),
        )
    }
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
    readOnly: Boolean = false,
) {
    // The field keeps what is typed in its own state: the IME and the model must not fight over the cursor.
    var local by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    // After a turn of the screen the field that had the focus gets it back.
    LaunchedEffect(Unit) { if (focus == field) runCatching { requester.requestFocus() } }
    HeaderLine(label, focused, last = true, modifier) {
        BasicTextField(
            value = local,
            onValueChange = {
                local = it
                onChange(it)
            },
            modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("field-${field.name}").focusRequester(requester)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) model.focused(field)
                }
                .semantics { if (local.text.isEmpty()) contentDescription = label },
            readOnly = readOnly,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { inner -> Box(Modifier.heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) { inner() } },
        )
    }
}

/** The message: no name above it, only a hint while it is empty (TalkBack still gets the name). */
@Composable
private fun BodyField(
    field: ComposeField,
    hint: String,
    state: MutableState<TextFieldValue>,
    focus: ComposeField?,
    model: ComposeViewModel,
    onChange: (TextFieldValue) -> Unit,
    requester: FocusRequester,
    readOnly: Boolean = false,
) {
    LaunchedEffect(Unit) { if (focus == field) runCatching { requester.requestFocus() } }
    BasicTextField(
        value = state.value,
        onValueChange = {
            state.value = it
            onChange(it)
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("field-${field.name}").focusRequester(requester)
            .onFocusChanged { if (it.isFocused) model.focused(field) }
            .semantics { contentDescription = hint },
        readOnly = readOnly,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                if (state.value.text.isEmpty()) {
                    Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                }
                inner()
            }
        },
    )
}

@Composable
private fun FromRow(ui: ComposeUi.Editing, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val chosen = ui.accounts.firstOrNull { it.id == ui.form.accountId }
    val pick = stringResource(R.string.compose_from_pick)
    Box {
        HeaderLine(
            stringResource(R.string.compose_from), focused = false, last = false,
            modifier = Modifier.clickable { open = true }
                .semantics(mergeDescendants = true) {
                    contentDescription = pick
                    chosen?.let { stateDescription = it.address }
                },
        ) {
            Row(Modifier.weight(1f).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (chosen != null) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(chosen.color)))
                    Text(chosen.address, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(painterResource(PrudiiIcons.CaretDown), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
private fun NoticeBar(notice: ComposeNotice, onDismiss: () -> Unit, modifier: Modifier) {
    val text = stringResource(
        when (notice) {
            ComposeNotice.SAVE_FAILED -> R.string.compose_notice_save
            ComposeNotice.DISCARD_FAILED -> R.string.compose_notice_discard
            ComposeNotice.NO_SPACE -> R.string.compose_notice_space
            ComposeNotice.UNREADABLE -> R.string.compose_notice_unreadable
            ComposeNotice.SEND_FAILED -> R.string.compose_notice_send
        },
    )
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 12.dp))
            TextButton(onDismiss) { Text(stringResource(R.string.compose_dismiss), color = MaterialTheme.colorScheme.inversePrimary) }
        }
    }
}

@Composable
private fun BlockerBar(blocker: SendBlocker, onAccount: () -> Unit, modifier: Modifier) {
    val text = when (blocker) {
        SendBlocker.NoRecipient -> stringResource(R.string.compose_blocker_no_recipient)
        is SendBlocker.BadRecipient -> stringResource(R.string.compose_blocker_bad_recipient, blocker.address)
        SendBlocker.FileLoading -> stringResource(R.string.compose_blocker_file_loading)
        SendBlocker.FileFailed -> stringResource(R.string.compose_blocker_file_failed)
        SendBlocker.TooLarge -> stringResource(R.string.compose_blocker_too_large)
        SendBlocker.NoServer -> stringResource(R.string.compose_blocker_no_server)
    }
    Surface(
        modifier.testTag("blocker"), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
            if (blocker == SendBlocker.NoServer) {
                TextButton(onAccount) { Text(stringResource(R.string.compose_blocker_open_account), color = MaterialTheme.colorScheme.inversePrimary) }
            }
        }
    }
}

/** The original under the new text: closed until the user asks for it. */
@Composable
private fun Quote(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(if (open) R.string.compose_quote_hide else R.string.compose_quote_show)
    TextButton({ open = !open }, Modifier.padding(horizontal = 8.dp).testTag("quote-toggle")) { Text(label) }
    if (open) {
        Text(
            text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("quote"),
        )
    }
}

/** The short line in the accent colour in front of the signature, as in the mail that goes out: 20 dp above, 14 dp below. */
@Composable
private fun SignatureDivider() {
    Column(Modifier.padding(start = 16.dp)) {
        Spacer(Modifier.height(20.dp))
        Box(Modifier.width(48.dp).height(2.dp).background(MaterialTheme.colorScheme.primary).testTag("signature_divider"))
        Spacer(Modifier.height(14.dp))
    }
}

/**
 * The page of the signature: in a dark design the colours go the way they do in the reading view and the ground stays
 * transparent, in a light one it is as the signature was made.
 */
internal fun signaturePage(html: String, dark: Boolean, ground: Int): String {
    val head = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
    if (!dark) return "<html><head>$head</head><body style=\"margin:8px;color:#000;background:transparent\">$html</body></html>"
    val hex = "%06x".format(ground and 0xFFFFFF)
    return "<html style=\"${MailFit.GROUND}:#$hex\"><head>$head</head>" +
        "<body style=\"margin:8px;color:#e5e5e5;background:transparent\">${MailFit.fit(html).darkHtml}</body></html>"
}

/** The HTML signature as a finished block below the text; the X leaves it out of this mail. No script, no network, no links. */
@Composable
private fun SignatureBlock(html: String, onRemove: () -> Unit, locked: Boolean) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val ground = colors.background.toArgb()
    val page = remember(html, dark, ground) { signaturePage(html, dark, ground) }
    var view by remember { mutableStateOf<android.webkit.WebView?>(null) }
    DisposableEffect(Unit) { onDispose { view?.destroy() } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("signature_block"), verticalAlignment = Alignment.Top) {
        androidx.compose.ui.viewinterop.AndroidView(
            modifier = Modifier.weight(1f).heightIn(min = 32.dp, max = 240.dp).testTag("signature_preview"),
            factory = { context ->
                android.webkit.WebView(context).apply {
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: android.webkit.WebView?, request: android.webkit.WebResourceRequest?) = true
                    }
                    settings.javaScriptEnabled = false
                    settings.blockNetworkLoads = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    isLongClickable = false
                }
            },
            update = {
                view = it
                // Only a changed signature is loaded again: the screen is redrawn at every key press.
                if (it.tag != page) {
                    it.tag = page
                    it.loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
                }
            },
        )
        IconButton(onRemove, enabled = !locked, modifier = Modifier.testTag("signature_remove")) {
            Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_signature_remove))
        }
    }
}
