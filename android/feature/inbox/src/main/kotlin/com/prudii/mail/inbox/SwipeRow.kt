package com.prudii.mail.inbox

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Test tag of the icon behind a swiped row. */
internal const val SWIPE_ICON = "swipe-icon"

private const val OUT_MILLIS = 120

/** The icon behind the row grows with the way of the finger and hops once the row is far enough. */
private const val ICON_FIRST = .6f
private const val ICON_NEAR = .9f
private const val ICON_FAR = 1.15f

/** What a swipe to one side does. [act] tells whether the row goes; one that [asks] comes straight back. */
internal class Swipe(
    val icon: Int,
    val label: String,
    val container: Color,
    val content: Color,
    val asks: Boolean = false,
    val act: () -> Deferred<Boolean>?,
)

/**
 * [undone] brings a row back that was swiped away. [onLeave]: the row is about to go. A side without an action leaves the gesture to
 * whatever lies around the row. In right-to-left languages the sides change.
 */
@Composable
internal fun SwipeRow(toEnd: Swipe?, toStart: Swipe?, undone: Flow<Unit>, onLeave: () -> Unit = {}, content: @Composable () -> Unit) {
    val forward by rememberUpdatedState(toEnd)
    val backward by rememberUpdatedState(toStart)
    // Towards the end of the line; the layout mirrors it.
    var shift by remember { mutableFloatStateOf(0f) }
    // The side it was pulled from. On its way back the row swings a little over; the other side must not look out then.
    var side by remember { mutableFloatStateOf(0f) }
    var far by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    var leaving by remember { mutableStateOf(false) }
    val leave by rememberUpdatedState(onLeave)
    val reduced by rememberUpdatedState(LocalReducedMotion.current)
    val motion = remember { arrayOfNulls<Job>(1) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1

    suspend fun glide(to: Float, spec: AnimationSpec<Float>) {
        if (reduced) shift = to else animate(shift, to, animationSpec = spec) { value, _ -> shift = value }
    }

    suspend fun finish(swipe: Swipe, width: Int) {
        leaving = true
        val moved: Deferred<Boolean>?
        try {
            if (!swipe.asks) {
                leave()
                glide(width * sign(shift), tween(OUT_MILLIS, easing = PrudiiMotion.Accelerate))
            }
        } finally {
            // Also if the row is scrolled away or the device turned meanwhile: the user has decided.
            moved = swipe.act()
        }
        // The list takes the row away, however long that takes, unless the user is quicker with undoing it.
        val gone = moved?.await() == true
        if (gone) undone.first()
        // From the far edge a bouncing row would swing over by a tenth of the screen.
        glide(0f, if (gone) PrudiiMotion.room(.5f) else if (swipe.asks) PrudiiMotion.bounce(.5f) else PrudiiMotion.fast(.5f))
        leaving = false
    }

    Box(
        Modifier.pointerInput(direction, toEnd != null, toStart != null) {
            fun offered(way: Float) = if (way > 0) forward != null else way < 0 && backward != null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (leaving) return@awaitEachGesture
                val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    val way = change.position - down.position
                    if (abs(way.x) > abs(way.y) && offered(over * direction)) change.consume()
                } ?: return@awaitEachGesture
                motion[0]?.cancel()
                far = minOf(size.width * 0.35f, 160.dp.toPx())
                var released = false
                try {
                    released = horizontalDrag(start.id) { change ->
                        val next = shift + change.positionChange().x * direction
                        change.consume()
                        val before = abs(shift)
                        shift = next.coerceIn(if (backward == null) 0f else -size.width.toFloat(), if (forward == null) 0f else size.width.toFloat())
                        side = sign(shift)
                        if (before < far && abs(shift) >= far) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                    }
                } finally {
                    val swipe = if (shift > 0) forward else backward
                    val width = size.width
                    motion[0] = scope.launch { if (released && swipe != null && abs(shift) >= far) finish(swipe, width) else glide(0f, PrudiiMotion.bounce(.5f)) }
                }
            }
        },
    ) {
        // Only what changes composes the row again, not each step of its way.
        val seen by remember { derivedStateOf { if (shift * side > 0) side else 0f } }
        val shown = if (seen > 0) toEnd else if (seen < 0) toStart else null
        if (shown != null) {
            val armed by remember { derivedStateOf { abs(shift) >= far } }
            Behind(shown, atStart = seen > 0, armed, { abs(shift) / far }, Modifier.matchParentSize())
        }
        Box(Modifier.offset { IntOffset(shift.roundToInt(), 0) }) {
            // Rows have no ground of their own; without one, the colour behind would show through. It is wider than the
            // row, because the open mail can have the very colour that lies behind it.
            if (shown != null) {
                Box(
                    Modifier.matchParentSize().padding(vertical = 1.dp)
                        .background(MaterialTheme.colorScheme.background, MaterialTheme.shapes.medium),
                )
            }
            content()
        }
    }
}

@Composable
private fun Behind(swipe: Swipe, atStart: Boolean, armed: Boolean, way: () -> Float, modifier: Modifier) = Row(
    modifier.aroundRow().background(swipe.container, MaterialTheme.shapes.medium).padding(horizontal = 16.dp),
    Arrangement.spacedBy(8.dp, if (atStart) Alignment.Start else Alignment.End),
    Alignment.CenterVertically,
) {
    val label = @Composable {
        Text(
            swipe.label, Modifier.weight(1f, fill = false),
            color = swipe.content, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
        )
    }
    if (!atStart) label()
    Icon(painterResource(swipe.icon), null, Modifier.testTag(SWIPE_ICON).then(iconSize(armed, way)), swipe.content)
    if (atStart) label()
}

@Composable
private fun iconSize(armed: Boolean, way: () -> Float): Modifier {
    if (LocalReducedMotion.current) return Modifier
    val hop = remember { Animatable(0f) }
    LaunchedEffect(armed) { hop.animateTo(if (armed) 1f else 0f, PrudiiMotion.bounce()) }
    return Modifier.graphicsLayer {
        val size = lerp(lerp(ICON_FIRST, ICON_NEAR, way().coerceIn(0f, 1f)), ICON_FAR, hop.value)
        scaleX = size
        scaleY = size
    }
}
