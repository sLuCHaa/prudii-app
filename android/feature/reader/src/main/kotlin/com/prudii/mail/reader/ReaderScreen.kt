package com.prudii.mail.reader

import android.content.ActivityNotFoundException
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.afterMailMotion
import com.prudii.mail.ui.hopsWhenSet
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/** The activity behind a context that may be wrapped (a themed or a cut-down one). */
internal tailrec fun activityOf(context: android.content.Context): android.app.Activity? = when (context) {
    is android.app.Activity -> context
    is android.content.ContextWrapper -> activityOf(context.baseContext)
    else -> null
}

@Composable
fun ReaderScreen(vm: ReaderViewModel, actions: ReaderActions, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsState()
    val context = LocalContext.current
    val activity = remember(context) { activityOf(context) }
    // A turn of the screen keeps the loads; leaving the mail stops them.
    DisposableEffect(vm) { onDispose { if (activity?.isChangingConfigurations != true) vm.leave() } }

    var viewer by rememberSaveable { mutableStateOf<Int?>(null) }
    val gallery = remember(vm) { Gallery() }
    var saving by remember { mutableStateOf<ReaderEvent.SaveAs?>(null) }
    var noLinkApp by remember { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val ask = saving
        saving = null
        if (uri != null && ask != null) {
            val resolver = context.applicationContext.contentResolver
            vm.save {
                withContext(Dispatchers.IO) {
                    try {
                        resolver.openOutputStream(uri)?.use { out -> ask.file.inputStream().use { it.copyTo(out) } }
                    } catch (_: Exception) {
                        // The place refused; there is nothing more to say than that no file arrived.
                    }
                }
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        val resolver = context.applicationContext.contentResolver
        if (tree != null) vm.saveAll { file, name, mime -> writeInto(resolver, tree, file, name, mime) }
    }
    LaunchedEffect(vm) {
        vm.event.collect { e ->
            when (e) {
                is ReaderEvent.SaveAs -> { saving = e; picker.launch(e.name) }
                // A picture that comes while another one is looked at does not push that away.
                is ReaderEvent.ViewImage -> if (viewer == null) viewer = picturesOf(vm.ui.value).indexOf(e.part).takeIf { it >= 0 }
                ReaderEvent.NoLinkApp -> noLinkApp = true
                is ReaderEvent.Write -> actions.onWrite(e.link)
            }
        }
    }
    val ask by vm.linkAsk.collectAsState()
    BackHandler(enabled = details || moving || ask != null) {
        when {
            ask != null -> vm.cancelLink()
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
                if (ev.type != KeyEventType.KeyDown || typing || viewer != null) return@onPreviewKeyEvent false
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
        Column(
            // Under the viewer nothing of the mail is read out.
            (if (viewer != null) Modifier.clearAndSetSemantics {} else Modifier)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        ) {
            when (val state = ui) {
                ReaderUi.Loading -> Column(Modifier.fillMaxSize()) { Bar(actions, null); Text(stringResource(R.string.reader_loading), Modifier.padding(24.dp)) }
                ReaderUi.Gone -> Column(Modifier.fillMaxSize()) { Bar(actions, null); Text(stringResource(R.string.reader_gone), Modifier.padding(24.dp).testTag("gone")) }
                is ReaderUi.Shown -> Shown(
                    vm, state, actions, gallery, onMoveSheet = { moving = true }, onDetails = { details = true },
                    onSaveAll = {
                        try {
                            folderPicker.launch(null)
                        } catch (_: ActivityNotFoundException) {
                            // A device without a file picker; the parts can still be shared one by one.
                        }
                    },
                )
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
        val pictures = picturesOf(ui)
        viewer?.takeIf { it in pictures.indices }?.let { first ->
            val files by vm.files.collectAsState()
            val parts by vm.parts.collectAsState()
            PictureViewer(
                pictures, first, gallery, { files[vm.keyOf(it)] }, { parts[vm.keyOf(it)] }, vm::need, onRetry = vm::again,
                onSave = { vm.part(it, PartAction.SAVE) }, onClose = { viewer = null },
            )
        }
    }
}

private fun picturesOf(ui: ReaderUi): List<AttachmentInfo> = (ui as? ReaderUi.Shown)?.mail?.attachments.orEmpty().filter(::isPicture)

@Composable
private fun Bar(actions: ReaderActions, mail: ReaderMail?, titleSeen: () -> Float = { 0f }, onMoveSheet: () -> Unit = {}) {
    var more by remember { mutableStateOf(false) }
    val line = MaterialTheme.colorScheme.outlineVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .drawBehind {
                val thick = 1.dp.toPx()
                drawRect(line, Offset(0f, size.height - thick), Size(size.width, thick), alpha = titleSeen())
            }
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.onBack?.let { back ->
            val text = stringResource(R.string.reader_back)
            IconButton(back, Modifier.semantics { contentDescription = text }.testTag("back")) { Icon(painterResource(PrudiiIcons.Back), null) }
        }
        val titled by remember(titleSeen) { derivedStateOf { titleSeen() > 0f } }
        // A picture of the subject for the eye; it is read out where it stands in the mail.
        if (mail != null && titled) Text(
            mail.subject,
            Modifier.weight(1f).padding(start = 4.dp).clearAndSetSemantics { testTag = "barTitle" }.graphicsLayer {
                val seen = titleSeen()
                alpha = seen
                translationY = 8.dp.toPx() * (1f - seen)
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        ) else Spacer(Modifier.weight(1f))
        if (mail != null) {
            val star = stringResource(if (mail.starred) R.string.reader_unstar else R.string.reader_star)
            IconButton({ actions.onStar(!mail.starred) }, Modifier.semantics { contentDescription = star }.testTag("star")) {
                Icon(
                    painterResource(if (mail.starred) PrudiiIcons.StarFilled else PrudiiIcons.Star), null,
                    Modifier.hopsWhenSet(mail.starred, mail.id),
                    tint = if (mail.starred) LocalMailColors.current.star else LocalContentColor.current,
                )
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
private fun Shown(
    vm: ReaderViewModel, s: ReaderUi.Shown, actions: ReaderActions, gallery: Gallery,
    onMoveSheet: () -> Unit, onDetails: () -> Unit, onSaveAll: () -> Unit,
) {
    val mail = s.mail
    val offline by vm.offline.collectAsState()
    val entries by vm.thread.collectAsState()
    val shown by vm.threadShown.collectAsState()
    val expanded by vm.expanded.collectAsState()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val ground = MaterialTheme.colorScheme.background
    var broken by rememberSaveable(mail.id) { mutableStateOf(false) }
    // The page has its final size; until then it is not seen.
    var ready by remember(mail.id) { mutableStateOf(false) }
    // The mail was wider than the screen; the user may then ask for its whole width.
    var wide by remember(mail.id) { mutableStateOf(false) }
    var whole by rememberSaveable(mail.id) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val reduced = LocalReducedMotion.current
    // Pixels; the subject of the page moves into the bar over the last bit of its way out.
    var subjectHeight by remember { mutableIntStateOf(0) }
    val titleSeen = remember(scroll, density, reduced) {
        {
            val way = with(density) { 24.dp.toPx() }
            when {
                subjectHeight == 0 -> 0f
                reduced -> if (scroll.value > subjectHeight) 1f else 0f
                else -> ((scroll.value - (subjectHeight - way / 2)) / way).coerceIn(0f, 1f)
            }
        }
    }
    val place = remember(scroll, density) { with(density) { ReplyBarPlace(8.dp.toPx(), 10.dp.toPx(), 60.dp.toPx()) } }
    LaunchedEffect(scroll, place) { snapshotFlow { scroll.value to scroll.maxValue }.collect { (y, max) -> place.scrolled(y, max) } }
    var room by remember { mutableStateOf(IntSize.Zero) }
    val stays = rememberTouchExploration() || with(density) { room.width >= WideReader.toPx() && room.height >= HighReader.toPx() }
    val scope = rememberCoroutineScope()
    var attachmentsAt by remember { mutableIntStateOf(0) }
    LaunchedEffect(vm) { vm.loadPictures() }
    var barHeight by remember { mutableIntStateOf(with(density) { 76.dp.roundToPx() }) }

    Column(Modifier.fillMaxSize()) {
        Bar(actions, mail, titleSeen, onMoveSheet)
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { room = it }) {
            // The page of a mail reaches the edges of the screen and keeps the edge itself; all else is inside of it.
            val outer = Modifier.widthIn(max = ReaderWidth).fillMaxWidth()
            val inner = outer.padding(horizontal = ReaderEdge)
            Column(Modifier.fillMaxSize().verticalScroll(scroll).testTag("mailScroll"), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Column(inner) {
                    Text(
                        mail.subject,
                        Modifier.fillMaxWidth().onSizeChanged { subjectHeight = it.height }.semantics { heading() }.testTag("subject"),
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp),
                    )
                    MailHead(mail, Modifier.padding(top = 4.dp))
                    if (mail.attachments.isNotEmpty()) AttachmentsChip(mail.attachments, {
                        scope.launch {
                            val goal = attachmentsAt - with(density) { 12.dp.roundToPx() }
                            if (reduced) scroll.scrollTo(goal) else scroll.animateScrollTo(goal, tween(215, easing = PrudiiMotion.Out))
                        }
                    })
                }
                ScamBanner(mail.scamLevel, mail.scamReasons, vm::allowSender, actions.onSpam, inner)
                if (offline) Text(stringResource(R.string.reader_offline), inner.testTag("offline"), color = MaterialTheme.colorScheme.error)
                val failed by vm.failed.collectAsState()
                TrackerLine(s.trackers, s.heldBack, s.canLoadImages, vm::loadImages, onDetails, inner, failed, vm::retry, s.missing, s.heldTracked, vm::showTracked, vm::refetchNow)
                when (val body = s.body) {
                    is Body.Plain -> PlainText(body.text, inner, onLink = vm::link)
                    is Body.Html -> if (broken) {
                        Text(stringResource(R.string.reader_broken), inner.testTag("broken"), style = MaterialTheme.typography.bodySmall)
                        PlainText(mail.text, inner, onLink = vm::link)
                    } else {
                        if (wide) Box(inner) { WidthToggle(wide, whole) { whole = !whole } }
                        MailWeb(
                            html = if (dark) body.darkHtml else body.html,
                            inline = { nr -> inlineBytes(vm, mail, body, nr) },
                            remote = { nr -> body.remote.getOrNull(nr)?.let { vm.fetchRemote(it) } ?: RemoteLoad.Blocked },
                            onLink = { href, text -> vm.link(href, text) },
                            onBroken = { broken = true },
                            // As high as the mail. The limit is far beyond any mail and keeps the layout within what Compose can measure.
                            modifier = outer.afterMailMotion(ready).heightIn(max = 50_000.dp).testTag("web"),
                            ground = ground.takeIf { dark },
                            whole = whole,
                            onWide = { wide = it },
                            onReady = { ready = true },
                        )
                    }
                }
                if (mail.attachments.isNotEmpty()) Attachments(
                    vm, mail.attachments, gallery, with(density) { room.width >= WideGallery.toPx() }, onSaveAll,
                    // Before the edge is added; the place in the column does not change while it is scrolled.
                    Modifier.onPlaced { attachmentsAt = it.positionInParent().y.roundToInt() }.then(inner),
                )
                ThreadList(entries, shown, expanded, vm::textOf, vm::toggleEntry, vm::showMore, inner)
                // Nothing of the mail ends under the bar or under the system's.
                if (actions.readOnly) Spacer(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
                else Spacer(Modifier.height(with(density) { barHeight.toDp() }))
            }
            if (!actions.readOnly) ReplyBar(
                mail.replyAll, place.away && !stays, actions, place::show,
                Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeight = it.height },
            )
        }
    }
}

/** Above a mail that was wider than the screen: its whole width, or back to reading it as it is. Nothing for a mail that fits. */
@Composable
internal fun WidthToggle(wide: Boolean, whole: Boolean, onToggle: () -> Unit) {
    // Not there at all for a mail that fits: it would still take its gap in the column.
    if (!wide) return
    // With reduced motion it fades within 120 ms and its width jumps.
    val reduced = LocalReducedMotion.current
    val comes = if (reduced) FADE_MILLIS else 110
    AnimatedVisibility(remember { MutableTransitionState(false).apply { targetState = true } }, enter = fadeIn(tween(comes))) {
        AssistChip(
            onClick = onToggle,
            label = {
                // The old words go in 80 ms, the new ones come in 160 ms.
                AnimatedContent(
                    whole, label = "widthToggle",
                    transitionSpec = {
                        if (reduced) (fadeIn(tween(FADE_MILLIS)) togetherWith fadeOut(tween(FADE_MILLIS))).using(null)
                        else fadeIn(tween(110, delayMillis = 55)) togetherWith fadeOut(tween(55))
                    },
                ) { showing ->
                    Text(stringResource(if (showing) R.string.reader_normal_width else R.string.reader_whole_width))
                }
            },
            modifier = Modifier.testTag("wholeWidth"),
        )
    }
}

private fun inlineBytes(vm: ReaderViewModel, mail: ReaderMail, body: Body.Html, nr: Int): java.io.InputStream? {
    val part = body.inline.getOrNull(nr) ?: return null
    return vm.inlineStream(mail.id, part)
}
