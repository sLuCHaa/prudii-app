package com.prudii.mail.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val TAP_ZOOM = 2.5f
private const val MAX_ZOOM = 5f

/** From here on a pulled picture goes back to its tile. */
private val PullAway = 96.dp
private val TileCorner = 16.dp

/** The whole picture in the middle of the screen, as large as it fits. */
internal fun fitRect(picture: Size, room: Size): Rect {
    val scale = min(room.width / picture.width, room.height / picture.height)
    val size = picture * scale
    return Rect(Offset((room.width - size.width) / 2, (room.height - size.height) / 2), size)
}

/** How far a picture may be moved from the middle: to its edges, not beyond. */
internal fun keepInside(offset: Offset, scale: Float, fit: Size, room: Size): Offset {
    val x = max(0f, (fit.width * scale - room.width) / 2)
    val y = max(0f, (fit.height * scale - room.height) / 2)
    return Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y))
}

/** The offset after the zoom goes from [old] to [new] while the point of the picture under [at] (from the middle) stays there. */
internal fun zoomAt(offset: Offset, old: Float, new: Float, at: Offset): Offset = at - (at - offset) * (new / old)

/** One picture that is looked at: how large, where, and how far it is pulled down. */
@Stable
private class Look {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var pull by mutableFloatStateOf(0f)

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** Where the picture is drawn, from where it [fit]s. [density]: pixels per dp. */
    fun place(fit: Rect, density: Float): Rect {
        val size = fit.size * (scale * (1f - min(.2f, pull / density / 1000f)))
        val middle = fit.center + offset + Offset(0f, pull)
        return Rect(Offset(middle.x - size.width / 2, middle.y - size.height / 2), size)
    }

    /** What the ground and the buttons keep while the picture is pulled away. */
    fun stays(density: Float, end: Float, least: Float) = max(least, 1f - pull / density / end)
}

/**
 * The pictures of the mail, full screen, one by one. The first grows out of its tile and the last goes back to its own; pulled down
 * it goes as well. Two fingers enlarge and move, a double tap enlarges.
 */
@Composable
internal fun PictureViewer(
    pictures: List<AttachmentInfo>,
    start: Int,
    gallery: Gallery,
    files: (AttachmentInfo) -> File?,
    states: (AttachmentInfo) -> PartState?,
    /** The picture is looked at and has to be there. */
    onNeed: (AttachmentInfo) -> Unit,
    /** The file is there but can not be read: fetch it again. */
    onRetry: (AttachmentInfo) -> Unit,
    onSave: (AttachmentInfo) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(start.coerceIn(pictures.indices)) { pictures.size }
    // After a turn of the screen it is simply there.
    var arrived by rememberSaveable { mutableStateOf(false) }
    val way = remember { Animatable(if (arrived) 1f else 0f) }
    val ground = remember { Animatable(if (arrived) 1f else 0f) }
    val bars = remember { Animatable(if (arrived) 1f else 0f) }
    var tile by remember { mutableStateOf<Rect?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var closing by remember { mutableStateOf(false) }
    val looks = remember { HashMap<Int, Look>() }
    // Pages that have something to show: a picture, or a word about why not.
    val drawn = remember { mutableStateMapOf<Int, Boolean>() }
    fun lookOf(page: Int) = looks.getOrPut(page) { Look() }

    LaunchedEffect(Unit) {
        if (arrived) return@LaunchedEffect
        launch { ground.animateTo(1f, tween(if (reduced) FADE_MILLIS else 200, easing = LinearEasing)) }
        launch { bars.animateTo(1f, if (reduced) tween(FADE_MILLIS) else tween(160, delayMillis = 120, easing = PrudiiMotion.Out)) }
        val first = pager.currentPage
        val picture = snapshotFlow { drawn[first] }.first { it != null } == true
        if (picture) {
            tile = gallery.places[first]?.translate(-origin)
            gallery.out = first
        }
        if (reduced) way.snapTo(1f) else way.animateTo(1f, PrudiiMotion.room(.001f))
        arrived = true
    }
    // The tile of the picture that is seen is empty, also when it is pulled down and the mail comes through.
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage to arrived }.collect { (page, there) -> if (there && !closing) gallery.out = page } }
    DisposableEffect(gallery) { onDispose { gallery.out = null } }

    fun close() {
        if (closing) return
        closing = true
        scope.launch {
            val page = pager.currentPage
            val picture = drawn[page] == true
            // On its way in it turns around where it is.
            if (way.value >= 1f || tile == null) tile = gallery.places[page]?.translate(-origin)
            gallery.out = page.takeIf { picture }
            coroutineScope {
                launch { bars.animateTo(0f, tween(110, easing = LinearEasing)) }
                launch { ground.animateTo(0f, if (reduced) tween(FADE_MILLIS) else PrudiiMotion.fast(.001f)) }
                if (!reduced) launch { way.animateTo(0f, PrudiiMotion.fast(.001f)) }
            }
            gallery.out = null
            onClose()
        }
    }
    BackHandler { close() }
    val density = LocalDensity.current.density
    Box(
        modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }
            .drawBehind { drawRect(Color.Black, alpha = (ground.value * lookOf(pager.currentPage).stays(density, 500f, .35f)).coerceIn(0f, 1f)) }
            .testTag("viewer"),
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !closing) { page ->
            val part = pictures[page]
            val current = pager.currentPage == page
            // A picture that is only passed on the way does not load.
            if (current) LaunchedEffect(part) { delay(VIEW_SETTLE_MS); onNeed(part) }
            Picture(
                part, files(part), states(part), gallery.small[page], lookOf(page), current,
                from = { if (current) tile else null },
                way = { if (current) way.value else 1f },
                // Without a tile to come from, and where nothing moves, it fades.
                seen = { if (reduced) ground.value else if (current && tile == null) way.value else 1f },
                onDrawn = { drawn[page] = it }, onAgain = { if (files(part) != null) onRetry(part) else onNeed(part) }, onPulledAway = ::close,
            )
        }
        ViewerBars(
            pictures, pager.currentPage, savable = files(pictures[pager.currentPage]) != null, onSave = { onSave(pictures[pager.currentPage]) }, onClose = ::close,
            seen = { bars.value * lookOf(pager.currentPage).stays(density, PullAway.value, 0f) },
        )
    }
    LightBarIcons()
}

/** The icons of the system are white while the ground is black. */
@Composable
private fun LightBarIcons() {
    val view = LocalView.current
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

@Composable
private fun ViewerBars(pictures: List<AttachmentInfo>, page: Int, savable: Boolean, onSave: () -> Unit, onClose: () -> Unit, seen: () -> Float) {
    val close = stringResource(R.string.reader_image_close)
    val save = stringResource(R.string.reader_att_save)
    val shade = Color.Black.copy(alpha = .55f)
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = seen() }) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(shade, Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = 56.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClose, Modifier.semantics { contentDescription = close }.testTag("viewerClose")) {
                Icon(painterResource(PrudiiIcons.Close), null, tint = Color.White)
            }
            Text(
                pictures[page].name, Modifier.weight(1f).padding(horizontal = 4.dp).testTag("viewerName"), color = Color.White,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            )
            if (savable) IconButton(onSave, Modifier.semantics { contentDescription = save }.testTag("viewerSave")) {
                Icon(painterResource(PrudiiIcons.Download), null, tint = Color.White)
            }
        }
        if (pictures.size > 1) Text(
            stringResource(R.string.reader_image_page, page + 1, pictures.size),
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, shade)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
        )
    }
}

private class Read(val picture: ImageBitmap?)

@Composable
private fun Picture(
    part: AttachmentInfo, file: File?, state: PartState?, small: ImageBitmap?, look: Look, current: Boolean,
    from: () -> Rect?, way: () -> Float, seen: () -> Float, onDrawn: (picture: Boolean) -> Unit, onAgain: () -> Unit, onPulledAway: () -> Unit,
) {
    // Null: not read yet. A picture that can not be read is something else.
    val read by produceState<Read?>(null, file) {
        value = null
        if (file != null) value = withContext(PictureReader) { Read(readPicture(file)?.asImageBitmap()) }
    }
    // The small one of the tile is there at once, the sharp one takes its place.
    val picture = read?.picture ?: small
    val failure = when {
        picture != null -> null
        read != null -> stringResource(R.string.reader_image_failed)
        else -> failureText(state)
    }
    LaunchedEffect(picture != null, failure != null) { if (picture != null || failure != null) onDrawn(picture != null) }
    LaunchedEffect(current) { if (!current) look.reset() }
    Box(Modifier.fillMaxSize().clipToBounds(), Alignment.Center) {
        when {
            picture != null -> {
                val path = remember { Path() }
                Canvas(
                    Modifier.fillMaxSize().semantics { contentDescription = part.name; role = Role.Image }
                        .looking(look, picture, onPulledAway).testTag("picture"),
                ) {
                    val whole = look.place(fitRect(Size(picture.width.toFloat(), picture.height.toFloat()), size), density)
                    val done = way()
                    val rect = from()?.let { lerp(it, whole, done) } ?: whole
                    drawPicture(picture, rect, if (from() == null) 0f else TileCorner.toPx() * (1f - done).coerceAtLeast(0f), seen().coerceIn(0f, 1f), path)
                }
            }
            failure != null -> TextButton(onAgain, Modifier.padding(24.dp).graphicsLayer { alpha = seen() }.testTag("viewerFailed")) {
                Text(failure, color = Color.White, textAlign = TextAlign.Center)
            }
            else -> {
                val loading = stringResource(R.string.reader_image_loading)
                val described = Modifier.size(48.dp).semantics { contentDescription = loading }.testTag("viewerLoading")
                val bytes = (state as? PartState.Loading)?.bytes ?: 0
                if (part.bytes > 0 && bytes > 0) CircularProgressIndicator(
                    { (bytes / part.bytes.toFloat()).coerceIn(0f, 1f) }, described, Color.White, 3.dp, Color.White.copy(alpha = .3f), gapSize = 0.dp,
                ) else CircularProgressIndicator(described, Color.White, 3.dp)
            }
        }
    }
}

/** Fills [rect] with the picture; what does not fit is cut, as in the tile. */
private fun DrawScope.drawPicture(picture: ImageBitmap, rect: Rect, corner: Float, alpha: Float, path: Path) {
    if (rect.width <= 0f || rect.height <= 0f) return
    val scale = max(rect.width / picture.width, rect.height / picture.height)
    path.rewind()
    path.addRoundRect(RoundRect(rect, CornerRadius(corner)))
    clipPath(path) {
        withTransform({
            translate(rect.center.x - picture.width * scale / 2, rect.center.y - picture.height * scale / 2)
            scale(scale, scale, Offset.Zero)
        }) { drawImage(picture, alpha = alpha) }
    }
}

private enum class Hand { OPEN, PULL, MOVE, ZOOM, OTHER }

/** Two fingers enlarge and move, one moves what is enlarged or pulls it down, a double tap enlarges. To the side is the pager's. */
@Composable
private fun Modifier.looking(look: Look, picture: ImageBitmap, onPulledAway: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val away by rememberUpdatedState(onPulledAway)
    val shape = Size(picture.width.toFloat(), picture.height.toFloat())
    return pointerInput(reduced) {
        detectTapGestures(onDoubleTap = { at -> scope.launch { look.toggle(at - size.toSize().middle(), shape, size.toSize(), reduced) } })
    }.pointerInput(reduced) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var hand = Hand.OPEN
            var moved = Offset.Zero
            var cancelled = false
            val room = size.toSize()
            val fit = fitRect(shape, room).size
            do {
                val event = awaitPointerEvent()
                cancelled = event.changes.any { it.isConsumed }
                val fingers = event.changes.count { it.pressed }
                if (fingers >= 2 && hand != Hand.PULL) hand = Hand.ZOOM
                val step = event.changes.firstOrNull { it.pressed }?.positionChange() ?: Offset.Zero
                if (hand == Hand.OPEN) {
                    moved += step
                    if (moved.getDistance() > viewConfiguration.touchSlop) {
                        val sideways = abs(moved.x) > abs(moved.y)
                        // At the edge of an enlarged picture a movement to the side goes on to the next one.
                        val stuck = keepInside(look.offset + Offset(moved.x, 0f), look.scale, fit, room).x == look.offset.x
                        hand = when {
                            look.scale > 1f -> if (sideways && stuck) Hand.OTHER else Hand.MOVE
                            !sideways && moved.y > 0 -> Hand.PULL
                            else -> Hand.OTHER
                        }
                    }
                }
                when (hand) {
                    Hand.PULL -> look.pull = max(0f, look.pull + step.y)
                    Hand.MOVE -> look.offset = keepInside(look.offset + step, look.scale, fit, room)
                    Hand.ZOOM -> if (fingers >= 2) {
                        val new = (look.scale * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                        val at = event.calculateCentroid(useCurrent = false) - room.middle()
                        look.offset = keepInside(zoomAt(look.offset, look.scale, new, at) + event.calculatePan(), new, fit, room)
                        look.scale = new
                    } else {
                        look.offset = keepInside(look.offset + step, look.scale, fit, room)
                    }
                    Hand.OPEN, Hand.OTHER -> Unit
                }
                if (hand != Hand.OPEN && hand != Hand.OTHER) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (hand == Hand.PULL) {
                if (!cancelled && look.pull > PullAway.toPx()) away() else scope.launch { look.letGo(reduced) }
            }
        }
    }
}

private fun Size.middle() = Offset(width / 2, height / 2)

/** Back to its place. */
private suspend fun Look.letGo(reduced: Boolean) {
    if (reduced) pull = 0f else animate(pull, 0f, animationSpec = PrudiiMotion.fast(.5f)) { value, _ -> pull = value.coerceAtLeast(0f) }
}

/** Enlarges around the point [at] (from the middle), or shows the whole picture again. */
private suspend fun Look.toggle(at: Offset, picture: Size, room: Size, reduced: Boolean) {
    val from = scale
    val was = offset
    val to = if (from > 1.01f) 1f else TAP_ZOOM
    val goal = if (to == 1f) Offset.Zero else keepInside(zoomAt(was, from, to, at), to, fitRect(picture, room).size, room)
    if (reduced) {
        scale = to
        offset = goal
    } else animate(0f, 1f, animationSpec = PrudiiMotion.fast(.001f)) { value, _ ->
        scale = from + (to - from) * value
        offset = lerp(was, goal, value)
    }
}

/** How long the viewer rests on a picture before it fetches it. */
private const val VIEW_SETTLE_MS = 250L
