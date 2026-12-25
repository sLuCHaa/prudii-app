package com.prudii.mail.inbox

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion

/** How long the mark takes from one entry to the next. */
internal const val MARK_MILLIS = 195

/** The coloured ground of the chosen entry of a menu. It lies behind all entries and moves to the one chosen next. */
internal class MovingMark {
    class Way(val from: Rect?, val part: Animatable<Float, *>)

    /** The chosen entry; [entries] and [index] tell how far it has come in itself. */
    class Place(val at: LayoutCoordinates, val owner: Any, val entries: EntriesMotion?, val index: Int)

    // New positions come in the same object.
    var ground by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())
    var place by mutableStateOf<Place?>(null, neverEqualPolicy())
    var way by mutableStateOf(Way(null, Animatable(1f)))

    /** Where it was seen last, within the ground. */
    var seen: Rect? = null
}

/** Moves when [chosen] changes. */
@Composable
internal fun rememberMovingMark(chosen: Any?): MovingMark {
    val reduced = LocalReducedMotion.current
    val mark = remember { MovingMark() }
    val way = remember(chosen) {
        val from = mark.seen.takeIf { !reduced }
        MovingMark.Way(from, Animatable(if (from == null) 1f else 0f))
    }
    SideEffect { mark.way = way }
    LaunchedEffect(way) { way.part.animateTo(1f, tween(MARK_MILLIS, easing = PrudiiMotion.Standard)) }
    return mark
}

/** Draws the mark behind the entries inside. [height]: of the mark, where the entries are higher than they look. [alpha]: how much of it is seen. */
internal fun Modifier.markGround(mark: MovingMark, color: Color, shape: Shape, height: Dp? = null, alpha: State<Float>? = null): Modifier = this
    .onGloballyPositioned { mark.ground = it }
    .drawBehind {
        val ground = mark.ground?.takeIf { it.isAttached }
        val place = mark.place?.takeIf { it.at.isAttached }
        if (ground == null || place == null) {
            mark.seen = null
            return@drawBehind
        }
        val whole = ground.localBoundingBoxOf(place.at, clipBounds = false)
        val end = if (height == null) whole else Rect(whole.left, whole.center.y - height.toPx() / 2, whole.right, whole.center.y + height.toPx() / 2)
        val now = mark.way.from?.let { lerp(it, end, mark.way.part.value) } ?: end
        mark.seen = now
        val come = place.entries?.part(place.index) ?: 1f
        clipRect {
            translate(now.left + entryShift(come, layoutDirection), now.top) {
                drawOutline(shape.createOutline(now.size, layoutDirection, this), color, alpha = come * (alpha?.value ?: 1f))
            }
        }
    }

/** An entry of the menu; the mark lies behind it while it is [selected]. */
@Composable
internal fun Modifier.markPlace(mark: MovingMark, selected: Boolean, entries: EntriesMotion? = null, index: Int = 0): Modifier {
    if (!selected) return this
    val owner = remember { Any() }
    DisposableEffect(mark) {
        // Scrolled away: nothing is there to be marked.
        onDispose { if (mark.place?.owner === owner) mark.place = null }
    }
    return onGloballyPositioned { mark.place = MovingMark.Place(it, owner, entries, index) }
}
