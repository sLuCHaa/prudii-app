package com.prudii.mail.reader

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.PartResult
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.afterMailMotion
import com.prudii.mail.ui.mailSender
import java.text.DateFormat
import java.util.Date

/** What the reader can do with the mail; the inbox owns these, so undo and counts stay in one place. */
class ReaderActions(
    val onBack: (() -> Unit)?,
    val onStar: (Boolean) -> Unit,
    val onUnread: () -> Unit,
    val onMove: (folderId: Long) -> Unit,
    val onSpam: () -> Unit,
    val onDelete: () -> Unit,
    val onPrevious: (() -> Unit)?,
    val onNext: (() -> Unit)?,
    val onReply: () -> Unit = {},
    val onReplyAll: () -> Unit = {},
    val onForward: () -> Unit = {},
    /** True while a draft is open beside the reader: nothing is deleted, answered or forwarded from here. */
    val readOnly: Boolean = false,
    /** A `mailto:` link of the mail was tapped. */
    val onWrite: (link: String) -> Unit = {},
)

@Composable
fun ReaderScreen(vm: ReaderViewModel, actions: ReaderActions, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsState()
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    // A turn of the screen keeps the loads; leaving the mail stops them.
    DisposableEffect(vm) { onDispose { if (activity?.isChangingConfigurations != true) vm.leave() } }

    var viewer by rememberSaveable { mutableStateOf<Int?>(null) }
    val viewed = remember { mutableStateOf<List<Pair<java.io.File, String>>>(emptyList()) }
    var saving by remember { mutableStateOf<ReaderEvent.SaveAs?>(null) }
    var noLinkApp by remember { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val ask = saving
        saving = null
        if (uri != null && ask != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out -> ask.file.inputStream().use { it.copyTo(out) } }
            } catch (_: Exception) {
                // The place refused; there is nothing more to say than that no file arrived.
            }
        }
    }
    LaunchedEffect(vm) {
        vm.event.collect { e ->
            when (e) {
                is ReaderEvent.SaveAs -> { saving = e; picker.launch(e.name) }
                is ReaderEvent.ViewImage -> {
                    val list = (viewed.value.filter { it.first != e.file } + (e.file to e.name))
                    viewed.value = list
                    viewer = list.indexOfFirst { it.first == e.file }
                }
                ReaderEvent.NoLinkApp -> noLinkApp = true
                is ReaderEvent.Write -> actions.onWrite(e.link)
            }
        }
    }
    val ask by vm.linkAsk.collectAsState()
    BackHandler(enabled = viewer != null || details || moving || ask != null) {
        when {
            ask != null -> vm.cancelLink()
            viewer != null -> viewer = null
            details -> details = false
            else -> moving = false
        }
    }
    val focus = remember { FocusRequester() }
    // No text field in the reader yet; the search of a later task sets this while it has the focus.
    val typing = false
    val canReplyAll = !actions.readOnly && (ui as? ReaderUi.Shown)?.mail?.replyAll == true
    val canReply = !actions.readOnly && ui is ReaderUi.Shown
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }

    Surface(
        modifier.fillMaxSize()
            .focusRequester(focus)
            .focusTarget()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || typing) return@onPreviewKeyEvent false
                // Ctrl, Alt and Meta belong to the system and to shortcuts of other programs.
                val plain = !ev.isCtrlPressed && !ev.isAltPressed && !ev.isMetaPressed
                when (ev.key) {
                    Key.DirectionDown -> actions.onNext?.also { it() } != null
                    Key.DirectionUp -> actions.onPrevious?.also { it() } != null
                    Key.Delete -> if (actions.readOnly) false else { actions.onDelete(); true }
                    Key.R -> if (plain && canReply) { actions.onReply(); true } else false
                    Key.A -> if (plain && canReplyAll) { actions.onReplyAll(); true } else false
                    Key.F -> if (plain && canReply) { actions.onForward(); true } else false
                    else -> false
                }
            },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            when (val state = ui) {
                ReaderUi.Loading -> Column(Modifier.fillMaxSize()) { Bar(actions, null); Text(stringResource(R.string.reader_loading), Modifier.padding(24.dp)) }
                ReaderUi.Gone -> Column(Modifier.fillMaxSize()) { Bar(actions, null); Text(stringResource(R.string.reader_gone), Modifier.padding(24.dp).testTag("gone")) }
                is ReaderUi.Shown -> Shown(vm, state, actions, onMoveSheet = { moving = true }, onDetails = { details = true })
            }
        }
        val shown = ui as? ReaderUi.Shown
        if (details && shown != null) TrackerSheet(shown.trackers, shown.canLoadImages, vm::loadImages) { details = false }
        ask?.let { LinkSheet(it, vm::cancelLink, vm::confirmLink) }
        if (noLinkApp) androidx.compose.material3.AlertDialog(
            onDismissRequest = { noLinkApp = false },
            text = { Text(stringResource(R.string.reader_no_link_app)) },
            confirmButton = { androidx.compose.material3.TextButton({ noLinkApp = false }) { Text(stringResource(R.string.reader_close)) } },
        )
        if (moving && shown != null) {
            val folders by vm.folders.collectAsState()
            MoveSheet(folders, null, true, { moving = false; actions.onMove(it) }) { moving = false }
        }
        viewer?.let { ImageViewer(viewed.value, it, { viewer = null }) }
    }
}

@Composable
private fun Bar(actions: ReaderActions, mail: ReaderMail?, onMoveSheet: () -> Unit = {}) {
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        actions.onBack?.let { back ->
            val text = stringResource(R.string.reader_back)
            IconButton(back, Modifier.semantics { contentDescription = text }.testTag("back")) { Icon(painterResource(PrudiiIcons.Back), null) }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        if (mail != null) {
            val star = stringResource(if (mail.starred) R.string.reader_unstar else R.string.reader_star)
            IconButton({ actions.onStar(!mail.starred) }, Modifier.semantics { contentDescription = star }.testTag("star")) {
                Icon(painterResource(if (mail.starred) PrudiiIcons.StarFilled else PrudiiIcons.Star), null)
            }
            val del = stringResource(R.string.reader_delete)
            if (!actions.readOnly) IconButton(actions.onDelete, Modifier.semantics { contentDescription = del }.testTag("delete")) { Icon(painterResource(PrudiiIcons.Trash), null) }
            val moreText = stringResource(R.string.reader_more)
            androidx.compose.foundation.layout.Box {
                IconButton({ more = true }, Modifier.semantics { contentDescription = moreText }.testTag("more")) { Icon(painterResource(PrudiiIcons.More), null) }
                DropdownMenu(more, { more = false }) {
                    if (!actions.readOnly) DropdownMenuItem({ Text(stringResource(R.string.reader_reply)) }, { more = false; actions.onReply() }, Modifier.testTag("replyItem"))
                    if (mail.replyAll && !actions.readOnly) DropdownMenuItem({ Text(stringResource(R.string.reader_reply_all)) }, { more = false; actions.onReplyAll() }, Modifier.testTag("replyAllItem"))
                    if (!actions.readOnly) DropdownMenuItem({ Text(stringResource(R.string.reader_forward)) }, { more = false; actions.onForward() }, Modifier.testTag("forwardItem"))
                    DropdownMenuItem({ Text(stringResource(R.string.reader_mark_unread)) }, { more = false; actions.onUnread() }, Modifier.testTag("unread"))
                    DropdownMenuItem({ Text(stringResource(R.string.reader_move)) }, { more = false; onMoveSheet() }, Modifier.testTag("moveItem"))
                    if (mail.folderRole != FolderRole.SPAM) DropdownMenuItem({ Text(stringResource(R.string.reader_spam)) }, { more = false; actions.onSpam() }, Modifier.testTag("spamItem"))
                }
            }
        }
    }
}

@Composable
private fun Shown(vm: ReaderViewModel, s: ReaderUi.Shown, actions: ReaderActions, onMoveSheet: () -> Unit, onDetails: () -> Unit) {
    val mail = s.mail
    val offline by vm.offline.collectAsState()
    val parts by vm.parts.collectAsState()
    val entries by vm.thread.collectAsState()
    val shown by vm.threadShown.collectAsState()
    val expanded by vm.expanded.collectAsState()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val ground = if (dark) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.background
    var broken by rememberSaveable(mail.id) { mutableStateOf(false) }
    // The page has its final size; until then it is not seen.
    var ready by remember(mail.id) { mutableStateOf(false) }
    // The mail was wider than the screen; the user may then ask for its whole width.
    var wide by remember(mail.id) { mutableStateOf(false) }
    var whole by rememberSaveable(mail.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Bar(actions, mail, onMoveSheet)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(mail.subject, Modifier.semantics { heading() }.testTag("subject"), style = MaterialTheme.typography.headlineSmall)
            Column {
                Text(mail.fromName.ifBlank { mail.fromAddress }, Modifier.mailSender(mail.id), style = MaterialTheme.typography.titleMedium)
                if (mail.fromName.isNotBlank()) Text(mail.fromAddress, style = MaterialTheme.typography.bodySmall)
                if (mail.recipients.isNotBlank()) Text(stringResource(R.string.reader_to, mail.recipients), style = MaterialTheme.typography.bodySmall)
                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(mail.receivedAt)), style = MaterialTheme.typography.bodySmall)
            }
            ScamBanner(mail.scamLevel, mail.scamReasons, vm::allowSender, actions.onSpam)
            if (offline) Text(stringResource(R.string.reader_offline), Modifier.testTag("offline"), color = MaterialTheme.colorScheme.error)
            TrackerLine(s.trackers, s.heldBack, s.canLoadImages, vm::loadImages, onDetails)
            when (val body = s.body) {
                is Body.Plain -> PlainText(body.text, onLink = vm::link)
                is Body.Html -> if (broken) {
                    Text(stringResource(R.string.reader_broken), Modifier.testTag("broken"), style = MaterialTheme.typography.bodySmall)
                    PlainText(mail.text, onLink = vm::link)
                } else {
                    WidthToggle(wide, whole) { whole = !whole }
                    MailWeb(
                        html = if (dark) body.darkHtml else body.html,
                        inline = { nr -> inlineBytes(vm, mail, body, nr) },
                        remote = { url -> if (url in body.remote) vm.fetchRemote(url) else null },
                        onLink = { href, text -> vm.link(href, text) },
                        onBroken = { broken = true },
                        // As high as the mail. The limit is far beyond any mail and keeps the layout within what Compose can measure.
                        modifier = Modifier.fillMaxWidth().afterMailMotion(ready).clip(MaterialTheme.shapes.medium).background(ground)
                            .heightIn(max = 50_000.dp).testTag("web"),
                        ground = ground.takeIf { dark },
                        whole = whole,
                        onWide = { wide = it },
                        onReady = { ready = true },
                    )
                }
            }
            if (mail.attachments.isNotEmpty()) {
                Text(stringResource(R.string.reader_attachments), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                for (part in mail.attachments) {
                    AttachmentRow(part, parts[vm.keyOf(part)], { vm.part(part, it) }, { vm.cancelPart(part) })
                }
            }
            ThreadList(entries, shown, expanded, vm::textOf, vm::toggleEntry, vm::showMore)
        }
        if (!actions.readOnly) ReplyButtons(mail.replyAll, actions)
    }
}

/** Above a mail that was wider than the screen: its whole width, or back to reading it as it is. Nothing for a mail that fits. */
@Composable
internal fun WidthToggle(wide: Boolean, whole: Boolean, onToggle: () -> Unit) {
    // Not there at all for a mail that fits: it would still take its gap in the column.
    if (!wide) return
    // With reduced motion it fades within 120 ms and its width jumps.
    val reduced = LocalReducedMotion.current
    val comes = if (reduced) FADE_MILLIS else 160
    AnimatedVisibility(remember { MutableTransitionState(false).apply { targetState = true } }, enter = fadeIn(tween(comes))) {
        AssistChip(
            onClick = onToggle,
            label = {
                // The old words go in 80 ms, the new ones come in 160 ms.
                AnimatedContent(
                    whole, label = "widthToggle",
                    transitionSpec = {
                        if (reduced) (fadeIn(tween(FADE_MILLIS)) togetherWith fadeOut(tween(FADE_MILLIS))).using(null)
                        else fadeIn(tween(160, delayMillis = 80)) togetherWith fadeOut(tween(80))
                    },
                ) { showing ->
                    Text(stringResource(if (showing) R.string.reader_normal_width else R.string.reader_whole_width))
                }
            },
            modifier = Modifier.testTag("wholeWidth"),
        )
    }
}

private fun inlineBytes(vm: ReaderViewModel, mail: ReaderMail, body: Body.Html, nr: String): java.io.InputStream? {
    val part = nr.toIntOrNull()?.let { body.inline.getOrNull(it) } ?: return null
    return vm.inlineStream(mail.id, part)
}

/** Under the mail, as in the mockup: reply, reply all (only with more than one other person), forward. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ReplyButtons(replyAll: Boolean, actions: ReaderActions) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ReplyButton(PrudiiIcons.Reply, R.string.reader_reply, "reply", actions.onReply)
        if (replyAll) ReplyButton(PrudiiIcons.ReplyAll, R.string.reader_reply_all, "replyAll", actions.onReplyAll)
        ReplyButton(PrudiiIcons.Forward, R.string.reader_forward, "forward", actions.onForward)
    }
}

@Composable
private fun ReplyButton(icon: Int, label: Int, tag: String, onClick: () -> Unit) {
    androidx.compose.material3.OutlinedButton(onClick, Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Icon(painterResource(icon), null, Modifier.padding(end = 8.dp))
        Text(stringResource(label))
    }
}
