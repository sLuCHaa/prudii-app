package com.prudii.mail.inbox

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.ReorderLabels
import com.prudii.mail.ui.ReorderState
import com.prudii.mail.ui.SyncLine
import com.prudii.mail.ui.arrivalSweep
import com.prudii.mail.ui.reorderHandle
import com.prudii.mail.ui.reorderItem
import com.prudii.mail.ui.reorderLongPress
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val CHANGE_MILLIS = 130
private const val HANDLE_AFTER = 45
private const val BUTTON_FROM = .9f

/** Whether the menu is arranged: its entries can be dragged and open nothing. Not saved, a new activity starts as usual. */
@Stable
internal class Arranging {
    var on by mutableStateOf(false)
}

/** Goes from 1 to 0 when arranging starts, and back. */
@Composable
internal fun Transition<Boolean>.usualPart(): State<Float> {
    val millis = if (LocalReducedMotion.current) FADE_MILLIS else CHANGE_MILLIS
    return animateFloat({ tween(millis) }, "usual") { on -> if (on) 0f else 1f }
}

/**
 * How many lines a text has while the menu is used as usual. The handle beside it takes some of its width, but may not make
 * the entry higher: the whole menu would jump under the finger.
 */
internal class TextLines(private val turn: Transition<Boolean>?) {
    private var seen by mutableIntStateOf(Int.MAX_VALUE)
    private val settled get() = turn == null || !turn.currentState && !turn.targetState

    fun atMost(most: Int = Int.MAX_VALUE) = if (settled) most else minOf(seen, most)

    fun see(layout: TextLayoutResult) {
        if (settled) seen = layout.lineCount
    }
}

@Composable
internal fun rememberTextLines(turn: Transition<Boolean>?): TextLines = remember(turn) { TextLines(turn) }

/** The title of the menu; while arranging it says so, and the way out stands beside it. */
@Composable
internal fun RowScope.ArrangeTitle(usual: String, arranging: Arranging, sync: SyncLine) {
    val reduced = LocalReducedMotion.current
    AnimatedContent(
        arranging.on,
        Modifier.weight(1f),
        transitionSpec = {
            // Both are as wide as the line, so there is no size to animate.
            val change = if (reduced) fadeIn(tween(FADE_MILLIS)) togetherWith fadeOut(tween(FADE_MILLIS))
            else {
                // The new title pushes the old one out, and back the other way.
                val way = if (targetState) 1 else -1
                (fadeIn(tween(CHANGE_MILLIS)) + slideInVertically(PrudiiMotion.room()) { it / 2 * way }) togetherWith
                    (fadeOut(tween(FADE_MILLIS)) + slideOutVertically(PrudiiMotion.room()) { -it / 2 * way })
            }
            change using null
        },
        contentAlignment = Alignment.CenterStart,
        label = "title",
    ) { on ->
        Text(
            if (on) stringResource(R.string.arrange) else usual,
            (if (on) Modifier else Modifier.arrivalSweep(sync)).fillMaxWidth().semantics {
                heading()
                if (on) liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleLarge,
        )
    }
    AnimatedVisibility(
        arranging.on,
        enter = if (reduced) fadeIn(tween(FADE_MILLIS)) else fadeIn(tween(CHANGE_MILLIS)) + scaleIn(PrudiiMotion.room(), BUTTON_FROM),
        exit = if (reduced) fadeOut(tween(FADE_MILLIS)) else fadeOut(tween(FADE_MILLIS)) + scaleOut(PrudiiMotion.fast(), BUTTON_FROM),
    ) {
        TextButton({ arranging.on = false }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.arrange_done)) }
    }
}

/** Back to the usual order; the entries glide there by themselves. */
@Composable
internal fun ResetOrder(shown: Boolean, onReset: () -> Unit) {
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        shown,
        enter = if (reduced) fadeIn(tween(FADE_MILLIS)) else fadeIn(tween(CHANGE_MILLIS)) + expandVertically(PrudiiMotion.room()),
        exit = if (reduced) fadeOut(tween(FADE_MILLIS)) else fadeOut(tween(FADE_MILLIS)) + shrinkVertically(PrudiiMotion.room()),
    ) {
        QuietButton(stringResource(R.string.arrange_reset), onReset, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp))
    }
}

/** An entry in a group that can be arranged; null if there is nothing to swap with. */
@Composable
internal fun <T : Any> Modifier.arrangeItem(order: ReorderState<T>?, key: Any): Modifier = if (order == null) this else reorderItem(order, key)

/** Holding the entry starts arranging and takes it along at once. Without a finger there is an action for it. */
@Composable
internal fun <T : Any> Modifier.arrangeOnHold(order: ReorderState<T>?, key: Any, arranging: Arranging): Modifier {
    if (order == null) return this
    val label = stringResource(R.string.arrange)
    return reorderLongPress(order, key) { arranging.on = true }.semantics {
        if (!arranging.on) customActions = listOf(CustomAccessibilityAction(label) { arranging.on = true; true })
    }
}

/** The end of an entry: its number, and while arranging the handle in the same place. */
@Composable
internal fun <T : Any> ArrangeEnd(
    order: ReorderState<T>?,
    key: Any,
    name: String,
    arranging: Arranging,
    turn: Transition<Boolean>,
    usual: State<Float>,
    number: @Composable () -> Unit,
) = Box(Modifier.widthIn(min = 8.dp), Alignment.CenterEnd) {
    val hidden = if (arranging.on) Modifier.clearAndSetSemantics {} else Modifier
    // Gone before the handle is there.
    Box(hidden.graphicsLayer { alpha = (usual.value * 2 - 1).coerceAtLeast(0f) }) { number() }
    if (order == null) return@Box
    val reduced = LocalReducedMotion.current
    turn.AnimatedVisibility(
        { it },
        enter = if (reduced) fadeIn(tween(FADE_MILLIS))
        else fadeIn(tween(CHANGE_MILLIS, HANDLE_AFTER)) + expandHorizontally(PrudiiMotion.room(), Alignment.Start, clip = false),
        exit = if (reduced) fadeOut(tween(FADE_MILLIS))
        else fadeOut(tween(FADE_MILLIS)) + shrinkHorizontally(PrudiiMotion.room(), Alignment.Start, clip = false),
    ) {
        val up = stringResource(R.string.arrange_up)
        val down = stringResource(R.string.arrange_down)
        val handle = stringResource(R.string.arrange_move, name)
        val place = stringResource(R.string.arrange_place)
        // On its way out it takes nothing along any more.
        val drags = if (arranging.on) Modifier.reorderHandle(order, key, ReorderLabels(handle, up, down) { at, of -> place.format(at, of) }) else Modifier
        Box(drags.size(48.dp), Alignment.Center) {
            Icon(painterResource(PrudiiIcons.Grip), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A touch beside the menu, which is [width] wide, ends the arranging; the menu stays. */
@Composable
internal fun Modifier.endsBeside(arranging: Arranging, width: Dp): Modifier {
    if (!arranging.on) return this
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(arranging, rtl) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val inside = if (rtl) size.width - down.position.x else down.position.x
            if (inside <= width.toPx()) return@awaitEachGesture
            down.consume()
            if (waitForUpOrCancellation(PointerEventPass.Initial) != null) arranging.on = false
        }
    }
}

private class Glide {
    var place: Offset? = null
    var order: Any? = null
    var offset by mutableStateOf(Offset.Zero)
    var job: Job? = null
}

/** Glides to its new place when [order] changes. Whatever else moves it takes it along at once. */
@Composable
internal fun Modifier.glidesToPlace(order: Any): Modifier {
    val glide = remember { Glide() }
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    return layout { measurable, constraints ->
        val part = measurable.measure(constraints)
        layout(part.width, part.height) {
            val own = coordinates
            val place = own?.parentLayoutCoordinates?.localPositionOf(own, Offset.Zero)
            if (place != null) {
                val before = glide.place
                if (before != null && before != place && glide.order != order && !reduced) {
                    val from = glide.offset + before - place
                    glide.job?.cancel()
                    glide.offset = from
                    glide.job = scope.launch {
                        animate(1f, 0f, animationSpec = PrudiiMotion.room(.002f)) { value, _ -> glide.offset = from * value }
                        glide.offset = Offset.Zero
                    }
                }
                glide.place = place
                glide.order = order
            }
            part.placeWithLayer(0, 0) {
                translationX = glide.offset.x
                translationY = glide.offset.y
            }
        }
    }
}
