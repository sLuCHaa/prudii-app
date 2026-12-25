package com.prudii.mail.inbox

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion
import kotlinx.coroutines.delay

private const val ROW_MILLIS = 150
private const val ROW_STEP = 17
private const val ROWS = 9
private val RowWay = 8.dp

/** The first mails of the app come in one after the other, once. */
internal class ListEntry(private val first: Int, private val reduced: Boolean) {
    private val end = if (reduced) FADE_MILLIS else ROW_MILLIS + ROW_STEP * (ROWS - 1)
    private val time = Animatable(0f)
    var done by mutableStateOf(false)
        private set

    suspend fun run() {
        time.animateTo(end.toFloat(), tween(end, easing = LinearEasing))
        done = true
    }

    /** The turn of the item at [index]; on a tall screen, the rest comes with the last. */
    fun turn(index: Int) = (index - first).coerceIn(0, ROWS - 1)

    fun modifier(turn: Int) = Modifier.graphicsLayer {
        if (reduced) alpha = time.value / end
        else {
            val part = PrudiiMotion.Out.transform(((time.value - ROW_STEP * turn) / ROW_MILLIS).coerceIn(0f, 1f))
            alpha = part
            translationY = RowWay.toPx() * (1f - part)
        }
    }
}

/** Starts with the first mails, not with what stands in for them. Null as soon as nothing moves. */
@Composable
internal fun rememberListEntry(model: InboxViewModel, mails: LazyPagingItems<InboxItem>, list: LazyListState): ListEntry? {
    val reduced = LocalReducedMotion.current
    val held = remember { arrayOfNulls<ListEntry>(1) }
    if (held[0] == null && !model.entered && mails.itemCount > 0 && mails.itemSnapshotList.items.isNotEmpty()) {
        held[0] = ListEntry(list.firstVisibleItemIndex, reduced)
    }
    val entry = held[0]
    if (entry != null) SideEffect { model.entered = true }
    LaunchedEffect(entry) { entry?.run() }
    return entry?.takeIf { !it.done }
}

/** The user has just taken mails out of the list, or got them [back]: only then the rows around move. */
internal class Gap(val back: Boolean)

/** Longer than any of the springs, and the database answers in that time. */
private const val GAP_MILLIS = 1_000L

@Composable
internal fun rememberGap(model: InboxViewModel): Gap? {
    val gap by model.gap.collectAsStateWithLifecycle()
    LaunchedEffect(gap) {
        gap?.let {
            delay(GAP_MILLIS)
            model.gapSettled(it)
        }
    }
    return gap
}

/** Lets an item of the list move while there is a [gap]. Everything else, such as new mail, just stands in its new place. */
@Composable
internal fun LazyItemScope.closesUp(gap: Gap?): Modifier {
    if (gap == null) return Modifier
    val reduced = LocalReducedMotion.current
    val item = when {
        reduced -> Modifier.animateItem(tween(FADE_MILLIS), null, tween(FADE_MILLIS))
        gap.back -> Modifier.animateItem(PrudiiMotion.room(), PrudiiMotion.room(IntOffset.VisibilityThreshold), null)
        else -> Modifier.animateItem(null, PrudiiMotion.fast(IntOffset.VisibilityThreshold), PrudiiMotion.fast())
    }
    // Rows have no ground of their own; the colour behind the swiped one would show through those that move over it.
    return item.background(MaterialTheme.colorScheme.background)
}

private const val LIST_GOES = 60
private const val LIST_COMES = 140
private const val LIST_SMALL = .98f

/** From one folder or filter to the next. */
internal fun AnimatedContentTransitionScope<String>.listChange(reduced: Boolean): ContentTransform {
    if (reduced) return fadeIn(tween(FADE_MILLIS)) togetherWith fadeOut(tween(FADE_MILLIS)) using null
    val comes = tween<Float>(LIST_COMES, LIST_GOES, PrudiiMotion.Decelerate)
    return (fadeIn(comes) + scaleIn(comes, LIST_SMALL)) togetherWith fadeOut(tween(LIST_GOES, easing = LinearEasing)) using null
}

private const val BAR_COMES = 130
private const val BAR_GOES = 60

/** Between the title line and the bar of the selection, which comes from [way] pixels above. */
internal fun AnimatedContentTransitionScope<Boolean>.barChange(reduced: Boolean, way: Int): ContentTransform {
    if (reduced) return fadeIn(tween(FADE_MILLIS)) togetherWith fadeOut(tween(FADE_MILLIS)) using null
    val fade = fadeIn(tween(BAR_COMES, easing = PrudiiMotion.Decelerate))
    val comes = if (targetState) fade + slideInVertically(tween(BAR_COMES, easing = PrudiiMotion.Decelerate)) { -way } else fade
    return comes togetherWith fadeOut(tween(BAR_GOES, easing = LinearEasing)) using
        SizeTransform(clip = false) { _, _ -> PrudiiMotion.fast(IntSize.VisibilityThreshold) }
}

/** The state as long as it is [still] this one; after that, the last one: what goes away does not change on its way. */
@Composable
internal fun lastOf(state: InboxState, still: Boolean): InboxState {
    val last = remember { arrayOf(state) }
    if (still) last[0] = state
    return last[0]
}
