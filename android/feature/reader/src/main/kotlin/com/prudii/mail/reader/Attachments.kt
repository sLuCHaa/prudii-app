package com.prudii.mail.reader

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** From this width of the reader on three pictures stand side by side. */
internal val WideGallery = 700.dp
private val TileShape = RoundedCornerShape(16.dp)
private val TileInk = Color.White

/** What the tiles and the viewer share, by the number of the picture in the mail. */
@Stable
internal class Gallery {
    val small = mutableStateMapOf<Int, ImageBitmap>()

    /** Where the tiles are, in the root. Read when a picture leaves or comes back. */
    val places = HashMap<Int, Rect>()

    /** The picture that is in the viewer; its tile is empty meanwhile. */
    var out by mutableStateOf<Int?>(null)
}

@Composable
internal fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

/** Why it did not work. Null: nothing to say. */
@Composable
internal fun failureText(state: PartState?): String? {
    val (text, again) = when (state) {
        is PartState.Done -> when (state.result) {
            PartResult.Offline -> R.string.reader_att_offline to true
            PartResult.Gone -> R.string.reader_att_gone to false
            PartResult.NoSpace -> R.string.reader_att_space to true
            PartResult.NeedsLogin -> R.string.reader_att_login to false
            PartResult.Failed -> R.string.reader_att_failed to true
            is PartResult.Ready -> return null
        }
        PartState.NoApp -> R.string.reader_att_noapp to false
        PartState.Blocked -> R.string.reader_att_installer to false
        else -> return null
    }
    return stringResource(text).let { if (again) stringResource(R.string.reader_att_retry, it) else it }
}

/** "3.3 of 4.8 MB", or the size. Empty: the server did not tell. */
@Composable
private fun sizeLine(part: AttachmentInfo, state: PartState?): String {
    val locale = currentLocale()
    val size = remember(part.bytes, locale) { if (part.bytes > 0) sizeText(part.bytes, locale) else "" }
    return when {
        state !is PartState.Loading -> size
        part.bytes <= 0 -> sizeText(state.bytes, locale)
        else -> stringResource(R.string.reader_att_progress, sizeWithin(state.bytes, part.bytes, locale), size)
    }
}

/** At the top of the mail: that there are attachments, how many and how large. A tap goes there. */
@Composable
internal fun AttachmentsChip(attachments: List<AttachmentInfo>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val count = pluralStringResource(R.plurals.reader_att_count, attachments.size, attachments.size)
    val total = attachments.sumOf { it.bytes.coerceAtLeast(0) }
    // A sum without the ones of unknown size would be wrong.
    val known = attachments.all { it.bytes > 0 }
    AssistChip(
        onClick, { Text(if (known) stringResource(R.string.reader_att_sum, count, sizeText(total, currentLocale())) else count) },
        modifier.testTag("attachmentsChip"),
        leadingIcon = { Icon(painterResource(PrudiiIcons.Attachment), null, Modifier.size(18.dp)) },
    )
}

/** The attachments of the mail: pictures as tiles, files as rows. */
@Composable
internal fun Attachments(
    vm: ReaderViewModel, attachments: List<AttachmentInfo>, gallery: Gallery, wide: Boolean, onSaveAll: () -> Unit, modifier: Modifier = Modifier,
) {
    val parts by vm.parts.collectAsState()
    val files by vm.files.collectAsState()
    val pictures = remember(attachments) { attachments.filter(::isPicture) }
    val others = remember(attachments) { attachments.filterNot(::isPicture) }
    Column(modifier.testTag("attachments"), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.reader_att_count, attachments.size, attachments.size),
                Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
            )
            if (attachments.size > 1) SaveAllButton(vm, onSaveAll)
        }
        val columns = if (pictures.size == 1) 1 else if (wide) 3 else 2
        pictures.indices.chunked(columns).forEach { line ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for (i in line) {
                    val part = pictures[i]
                    val key = vm.keyOf(part)
                    PictureTile(
                        part, i, parts[key], files[key], gallery, { vm.part(part, it) }, { vm.cancelPart(part) },
                        if (columns == 1) Modifier.weight(1f, fill = false).widthIn(max = if (wide) 480.dp else 720.dp).fillMaxWidth().aspectRatio(16f / 10f)
                        else Modifier.weight(1f).aspectRatio(4f / 3f),
                    )
                }
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        for (part in others) {
            val key = vm.keyOf(part)
            FileRow(part, parts[key], files[key], { vm.part(part, it) }, { vm.cancelPart(part) })
        }
    }
}

@Composable
private fun SaveAllButton(vm: ReaderViewModel, onSaveAll: () -> Unit) {
    val state by vm.saveAll.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        state?.let {
            val failed = !it.running && it.saved < it.total
            Text(
                stringResource(R.string.reader_att_saved, it.saved, it.total),
                Modifier.padding(horizontal = 8.dp).semantics { if (!it.running) liveRegion = LiveRegionMode.Polite }.testTag("saved"),
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Everything has arrived: nothing is left to ask for.
        if (state?.let { !it.running && it.saved == it.total } != true) {
            TextButton(onSaveAll, Modifier.testTag("saveAll"), enabled = state?.running != true) { Text(stringResource(R.string.reader_att_save_all)) }
        }
    }
}

/** The whole name, which the row may cut, and what can be done. */
@Composable
private fun PartMenu(part: AttachmentInfo, open: Boolean, onClose: () -> Unit, onAction: (PartAction) -> Unit) {
    fun act(action: PartAction) {
        onClose()
        onAction(action)
    }
    DropdownMenu(open, onClose) {
        Text(
            part.name, Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp).testTag("fullName"),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
        DropdownMenuItem({ Text(stringResource(R.string.reader_att_open)) }, { act(if (isPicture(part)) PartAction.VIEW else PartAction.OPEN) })
        DropdownMenuItem({ Text(stringResource(R.string.reader_att_share)) }, { act(PartAction.SHARE) })
        DropdownMenuItem({ Text(stringResource(R.string.reader_att_save)) }, { act(PartAction.SAVE) })
    }
}

/** Follows the bytes; turns if the size is not known. */
@Composable
private fun Ring(part: AttachmentInfo, state: PartState.Loading, color: Color, track: Color, modifier: Modifier = Modifier) {
    if (part.bytes <= 0) CircularProgressIndicator(modifier, color, 3.dp, track)
    else {
        val done = animateFloatAsState((state.bytes / part.bytes.toFloat()).coerceIn(0f, 1f), tween(120, easing = LinearEasing), label = "ring")
        CircularProgressIndicator({ done.value }, modifier, color, 3.dp, track, gapSize = 0.dp)
    }
}

@Composable
private fun CancelButton(part: AttachmentInfo, onCancel: () -> Unit, tint: Color) {
    val text = stringResource(R.string.reader_att_cancel, part.name)
    IconButton(onCancel, Modifier.semantics { contentDescription = text }.testTag("cancel")) { Icon(painterResource(PrudiiIcons.Close), null, tint = tint) }
}

/** A short jerk to the side when a load that was seen to run has failed. */
@Composable
private fun Modifier.jerk(state: PartState?): Modifier {
    if (LocalReducedMotion.current) return this
    val side = remember { Animatable(0f) }
    var ran by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        when {
            state is PartState.Loading -> ran = !state.quiet
            ran && state is PartState.Done && state.result !is PartResult.Ready -> {
                ran = false
                side.animateTo(0f, keyframes {
                    durationMillis = 240
                    -6f at 80 using PrudiiMotion.Out
                    5f at 160 using PrudiiMotion.Out
                })
            }
            else -> ran = false
        }
    }
    return graphicsLayer { translationX = side.value.dp.toPx() }
}

/** One picture. Without its file: a sign, the name and the size. */
@Composable
private fun PictureTile(
    part: AttachmentInfo, index: Int, state: PartState?, file: File?, gallery: Gallery,
    onAction: (PartAction) -> Unit, onCancel: () -> Unit, modifier: Modifier,
) {
    val source = remember { MutableInteractionSource() }
    var menu by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val reduced = LocalReducedMotion.current
    LaunchedEffect(file, size) {
        if (file == null || size == IntSize.Zero) return@LaunchedEffect
        withContext(PictureReader) { readPicture(file, size.width to size.height) }?.let { gallery.small[index] = it.asImageBitmap() }
    }
    val picture = gallery.small[index]
    val seen = animateFloatAsState(if (picture != null) 1f else 0f, tween(if (reduced) FADE_MILLIS else 160, easing = PrudiiMotion.Out), label = "tile")
    val line = sizeLine(part, state)
    val failure = failureText(state)
    val ground = MaterialTheme.colorScheme.surfaceContainerLow
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier
            .onGloballyPositioned { gallery.places[index] = Rect(it.positionInRoot(), it.size.toSize()) }
            .graphicsLayer { alpha = if (gallery.out == index) 0f else 1f }
            .jerk(state).pressed(source).clip(TileShape).background(ground)
            .onSizeChanged { size = it }
            .combinedClickable(
                interactionSource = source, indication = LocalIndication.current, role = Role.Image,
                onLongClickLabel = stringResource(R.string.reader_att_menu, part.name), onLongClick = { menu = true },
            ) { onAction(PartAction.VIEW) }
            .testTag("picture$index"),
    ) {
        if (picture == null && state !is PartState.Loading) {
            Icon(painterResource(PrudiiIcons.Image), null, Modifier.align(Alignment.Center).padding(bottom = 20.dp).size(32.dp), quiet)
        }
        if (picture != null) Image(picture, null, Modifier.fillMaxSize().graphicsLayer { alpha = seen.value }, contentScale = ContentScale.Crop)
        val ink = if (picture != null) TileInk else MaterialTheme.colorScheme.onSurface
        val small = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .then(if (picture != null) Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .72f)))) else Modifier)
                .padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 8.dp),
        ) {
            // Large letters: the name gets a line of its own.
            if (LocalDensity.current.fontScale > 1.3f || failure != null) {
                Name(part, ink, small)
                if (failure != null) Text(
                    failure, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("attState"),
                    color = if (picture != null) TileInk else MaterialTheme.colorScheme.error, style = small, maxLines = 3, overflow = TextOverflow.Ellipsis,
                ) else if (line.isNotEmpty()) Text(line, color = ink, maxLines = 1, style = small)
            } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Name(part, ink, small, Modifier.weight(1f))
                if (line.isNotEmpty()) Text(line, color = ink, maxLines = 1, style = small)
            }
        }
        if (state is PartState.Loading) Box(Modifier.align(Alignment.Center).padding(bottom = 20.dp), Alignment.Center) {
            Box(Modifier.size(48.dp).background(Color.Black.copy(alpha = .55f), CircleShape))
            Ring(part, state, TileInk, TileInk.copy(alpha = .3f), Modifier.size(44.dp))
            // What loads by itself needs no way to stop it.
            if (!state.quiet) CancelButton(part, onCancel, TileInk)
        }
        PartMenu(part, menu, { menu = false }, onAction)
    }
}

/** One line; a long name is cut in the middle, so that its version and ending stay. */
@Composable
private fun Name(part: AttachmentInfo, color: Color, style: TextStyle, modifier: Modifier = Modifier) =
    Text(part.name, modifier, color = color, style = style, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)

/** One file: a sign in the color of its kind, name, size and a menu. A tap loads and opens it. */
@Composable
internal fun FileRow(
    part: AttachmentInfo, state: PartState?, file: File?, onAction: (PartAction) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier,
) {
    val source = remember { MutableInteractionSource() }
    var menu by remember { mutableStateOf(false) }
    val failure = failureText(state)
    val menuText = stringResource(R.string.reader_att_menu, part.name)
    Column(modifier.fillMaxWidth()) {
        PrudiiCard(Modifier.jerk(state).pressed(source)) {
            Row(
                Modifier.fillMaxWidth()
                    .combinedClickable(
                        interactionSource = source, indication = LocalIndication.current, role = Role.Button,
                        onLongClickLabel = menuText, onLongClick = { menu = true },
                    ) { onAction(PartAction.OPEN) }
                    .heightIn(min = 68.dp).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Sign(part, state)
                Column(Modifier.weight(1f)) {
                    Name(part, MaterialTheme.colorScheme.onSurface, MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                    if (failure != null) Text(
                        failure, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("attState"),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    ) else sizeLine(part, state).takeIf { it.isNotEmpty() }?.let {
                        Text(
                            it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                }
                if (state is PartState.Loading) CancelButton(part, onCancel, MaterialTheme.colorScheme.onSurfaceVariant)
                else Box {
                    IconButton({ menu = true }, Modifier.semantics { contentDescription = menuText }.testTag("attMenu")) {
                        Icon(painterResource(PrudiiIcons.More), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PartMenu(part, menu, { menu = false }, onAction)
                }
            }
        }
        // Only what was loaded has a file here, and a PDF is only loaded when somebody asks for it.
        if (file != null && kindOf(part) == PartKind.PDF) PagePreview(file) { onAction(PartAction.OPEN) }
    }
}

/** The color and the letters of the kind; around it the ring while it loads, over it a tick when it has arrived. */
@Composable
private fun Sign(part: AttachmentInfo, state: PartState?) {
    val reduced = LocalReducedMotion.current
    val tick = remember { Animatable(0f) }
    val tickSize = remember { Animatable(1f) }
    var ran by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        val arrived = ran && (state == PartState.NoApp || (state as? PartState.Done)?.result is PartResult.Ready)
        ran = state is PartState.Loading
        if (!arrived) {
            tick.snapTo(0f)
            return@LaunchedEffect
        }
        if (reduced) tick.animateTo(1f, tween(FADE_MILLIS)) else {
            tick.snapTo(1f)
            tickSize.snapTo(.6f)
            tickSize.animateTo(1f, PrudiiMotion.bounce())
        }
        delay(350)
        tick.animateTo(0f, tween(if (reduced) FADE_MILLIS else 200, easing = LinearEasing))
    }
    Box(Modifier.size(52.dp), Alignment.Center) {
        val shape = RoundedCornerShape(12.dp)
        Box(Modifier.size(44.dp).background(Color(kindOf(part).color), shape).clearAndSetSemantics {}, Alignment.Center) {
            val sign = signOf(part)
            // Part of the picture: it does not grow with the letters of the system, there is no room for that.
            val letters = with(LocalDensity.current) { 12.dp.toSp() }
            if (sign == null) Icon(painterResource(PrudiiIcons.Attachment), null, tint = Color.White)
            else Text(sign, color = Color.White, fontSize = letters, lineHeight = letters, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (state is PartState.Loading) {
            Ring(part, state, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.outlineVariant, Modifier.size(52.dp).testTag("ring"))
        }
        Box(
            Modifier.size(44.dp).graphicsLayer { alpha = tick.value; scaleX = tickSize.value; scaleY = tickSize.value }
                .background(LocalMailColors.current.signal, shape),
            Alignment.Center,
        ) { Icon(painterResource(PrudiiIcons.Selected), null, tint = MaterialTheme.colorScheme.background) }
    }
}

/** The head of the first page. Nothing at all if it can not be read. */
@Composable
private fun PagePreview(file: File, onClick: () -> Unit) {
    var width by remember { mutableStateOf(0) }
    val reduced = LocalReducedMotion.current
    val page by produceState<ImageBitmap?>(null, file, width) {
        if (width > 0) value = withContext(PictureReader) { readPage(file, width) }?.asImageBitmap()
    }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        page?.let {
            AnimatedVisibility(
                remember { MutableTransitionState(false).apply { targetState = true } },
                enter = if (reduced) fadeIn(tween(FADE_MILLIS)) else fadeIn(PrudiiMotion.room()) + expandVertically(PrudiiMotion.room(IntSize(1, 1))),
            ) {
                PrudiiCard(Modifier.padding(top = 8.dp)) {
                    // For the eye only: the row above does the same and has a name.
                    Image(
                        it, null,
                        Modifier.fillMaxWidth().aspectRatio(it.width / it.height.toFloat())
                            .combinedClickable(onClick = onClick).clearAndSetSemantics { }.testTag("pdfPreview"),
                        contentScale = ContentScale.FillWidth,
                    )
                }
            }
        }
    }
}

/** A new file in the folder the user has chosen. False: it refused; then no half file stays. */
internal suspend fun writeInto(resolver: ContentResolver, tree: Uri, file: File, name: String, mime: String): Boolean = withContext(Dispatchers.IO) {
    var target: Uri? = null
    try {
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        target = DocumentsContract.createDocument(resolver, folder, mime.ifBlank { "application/octet-stream" }, name)
        val out = target?.let { resolver.openOutputStream(it) }
        out?.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        out != null
    } catch (_: Exception) {
        try {
            target?.let { DocumentsContract.deleteDocument(resolver, it) }
        } catch (_: Exception) {
            // It refuses that too.
        }
        false
    }
}
