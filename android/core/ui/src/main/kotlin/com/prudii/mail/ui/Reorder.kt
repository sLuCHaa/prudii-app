package com.prudii.mail.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker1D
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How long an entry is held until it lifts. */
private const val HOLD_MILLIS = 380L

private const val LIFTED = .02f
private const val SHADE_MILLIS = 130
private val LiftShape = RoundedCornerShape(14.dp)

/** How far beyond the middle of the next place, so that a trembling finger does not swap back and forth. */
private val Slack = 6.dp

/** How far an entry can be pulled beyond the list. It gets harder on the way. */
private val Beyond = 14.dp

/** Nearer to the edge than this the list scrolls, up to [ScrollSpeed] per second. */
private val ScrollEdge = 64.dp
private val ScrollAfter = 8.dp
private val ScrollSpeed = 900.dp
private val MaxThrow = 1500.dp

/** What a screen reader says at a handle. [place] is said again after each move: the place, from 1, and how many there are. */
class ReorderLabels(val handle: String, val up: String, val down: String, val place: (place: Int, count: Int) -> String)

/**
 * The place of the entry [from] when its middle is at [centre]. It moves on when its edge is [slack] beyond the middle of a
 * neighbour, so rows of any height reach every place. [tops] and [heights] are those of the present order.
 */
internal fun targetIndex(tops: List<Float>, heights: List<Float>, from: Int, centre: Float, slack: Float): Int {
    val half = heights[from] / 2
    var to = from
    while (to < tops.lastIndex && centre + half > tops[to + 1] + heights[to + 1] / 2 + slack) to++
    if (to == from) while (to > 0 && centre - half < tops[to - 1] + heights[to - 1] / 2 - slack) to--
    return to
}

/** One entry on the screen: its place in the list, and how far from there it is seen. */
private class Slot {
    var coordinates: LayoutCoordinates? = null
    var top by mutableFloatStateOf(0f)
    var height = 0f
    var seenMoves = -1
    var offset by mutableFloatStateOf(0f)
    var speed = 0f
    var above by mutableStateOf(false)
    var glide: Job? = null
    val view = BringIntoViewRequester()
}

/**
 * The order of a list while an entry is dragged, and after that until the source has it too. Show [items], each inside of
 * `key`, as direct children of one column with even spacing. Inside of a lazy list the whole group is one item of it.
 */
@Stable
class ReorderState<T : Any> internal constructor(private val key: (T) -> Any, private val scope: CoroutineScope) {
    var items: List<T> by mutableStateOf(emptyList())
        private set

    /** The key of the entry under the finger. */
    var dragged: Any? by mutableStateOf(null)
        private set

    internal var onDone: (List<T>) -> Unit = {}
    internal var density = Density(1f)
    internal var reduced = false
    internal var haptic: HapticFeedback? = null
    internal var scroll: ScrollableState? = null

    private var source: List<T> = emptyList()

    /** Orders the source may still show although the entry was put down since. */
    private val outdated = mutableListOf<List<Any>>()
    private var before = emptyList<Any>()

    /** Counts changes of the order: only then entries glide, not when the whole list is moved. */
    private var moves by mutableIntStateOf(0)
    private val slots = HashMap<Any, Slot>()

    private var dragTop by mutableFloatStateOf(0f)
    private var finger = 0f
    private var fingerInRoot = 0f
    private var takenAt = 0f
    private var grab = 0f
    private var tracker = VelocityTracker1D(isDataDifferential = false)
    private var scrolling: Job? = null

    private val keys get() = items.map(key)

    internal fun placeOf(key: Any): Int = keys.indexOf(key)

    // ---- the source ----

    internal fun update(list: List<T>) {
        if (list == source) return
        val first = source.isEmpty() && items.isEmpty()
        val old = source.map(key)
        source = list
        val new = list.map(key)
        if (first) {
            items = list
            return
        }
        if (dragged != null && dragged !in new) {
            dragged = null
            arrange(before)
        }
        val own = if (dragged != null) before else keys
        when {
            sameOrder(new, old) -> Unit // it has not answered yet
            sameOrder(new, own) -> outdated.clear()
            outdated.any { sameOrder(new, it) } -> Unit
            else -> outdated.clear()
        }
        arrange(if (dragged != null || outdated.isNotEmpty()) keys else new)
    }

    private fun sameOrder(a: List<Any>, b: List<Any>): Boolean = a.filter(b.toSet()::contains) == b.filter(a.toSet()::contains)

    /** The entries of the source in this [order]; what is not in it comes after the entry it follows in the source. */
    private fun arranged(order: List<Any>): List<T> {
        val byKey = source.associateBy(key)
        val known = order.toSet()
        val result = order.mapNotNullTo(ArrayList()) { byKey[it] }
        source.forEachIndexed { i, item ->
            if (key(item) !in known) result.add(if (i == 0) 0 else result.indexOf(source[i - 1]) + 1, item)
        }
        return result
    }

    private fun arrange(order: List<Any>) {
        val new = arranged(order)
        if (!sameOrder(new.map(key), keys)) moves++
        items = new
    }

    /** The order changed from [before] by the person here. */
    private fun report() {
        outdated += source.map(key)
        outdated += before
        onDone(items)
    }

    // ---- places ----

    private fun slot(key: Any) = slots.getOrPut(key) { Slot() }

    internal fun forget(key: Any) {
        slots.remove(key)?.glide?.cancel()
    }

    internal fun requester(key: Any) = slot(key).view

    internal fun placed(key: Any, coordinates: LayoutCoordinates, height: Int) {
        val slot = slot(key)
        val top = coordinates.parentLayoutCoordinates?.localPositionOf(coordinates, Offset.Zero)?.y ?: return
        val from = slot.top
        val known = slot.seenMoves >= 0
        slot.coordinates = coordinates
        slot.height = height.toFloat()
        slot.top = top
        if (known && slot.seenMoves != moves && top != from && key != dragged) glide(slot, slot.offset + from - top)
        slot.seenMoves = moves
    }

    /** How far from its place the entry is seen. */
    internal fun offset(key: Any): Float = slot(key).let { if (key == dragged) dragTop - it.top else it.offset }

    internal fun depth(key: Any): Float = if (key == dragged) 2f else if (slot(key).above) 1f else 0f

    private fun glide(slot: Slot, from: Float) {
        slot.glide?.cancel()
        if (reduced || from == 0f) {
            slot.rest()
            return
        }
        slot.offset = from
        slot.glide = scope.launch {
            animate(from, 0f, slot.speed, PrudiiMotion.room(.5f)) { value, speed ->
                slot.offset = value
                slot.speed = speed
            }
            slot.rest()
        }
    }

    private fun Slot.rest() {
        offset = 0f
        speed = 0f
        above = false
    }

    // ---- the finger; its place is that in the root ----

    internal fun start(key: Any, at: Float): Boolean {
        val slot = slots[key]
        val list = slot?.coordinates?.takeIf { it.isAttached }?.parentLayoutCoordinates
        if (dragged != null || list == null || key !in keys) return false
        slot.glide?.cancel()
        dragTop = slot.top + slot.offset
        slot.rest()
        slot.above = true
        finger = list.fromRoot(at)
        fingerInRoot = at
        takenAt = at
        grab = finger - dragTop
        before = keys
        tracker = VelocityTracker1D(isDataDifferential = false)
        dragged = key
        haptic?.performHapticFeedback(HapticFeedbackType.LongPress)
        return true
    }

    internal fun drag(key: Any, at: Float, millis: Long) {
        if (key != dragged) return
        val list = list() ?: return
        fingerInRoot = at
        finger = list.fromRoot(at)
        tracker.addDataPoint(millis, at)
        follow()
        if (scrolling?.isActive != true && scrollSpeed() != 0f) scrolling = scope.launch { scrollAlong() }
    }

    internal fun drop(key: Any) {
        if (key != dragged) return
        if (keys == arranged(before).map(this.key)) return cancel(key)
        haptic?.performHapticFeedback(HapticFeedbackType.GestureEnd)
        letGo(key)
        report()
    }

    internal fun cancel(key: Any) {
        if (key != dragged) return
        letGo(key)
        arrange(if (outdated.isEmpty()) source.map(this.key) else before)
    }

    /** From under the finger to its place; the speed of the finger counts only on the way there. */
    private fun letGo(key: Any) {
        val slot = slot(key)
        val from = dragTop - slot.top
        val most = with(density) { MaxThrow.toPx() }
        val speed = tracker.calculateVelocity().coerceIn(-most, most)
        slot.speed = if (speed * from < 0) speed else 0f
        scrolling?.cancel()
        dragged = null
        glide(slot, from)
    }

    private fun list(): LayoutCoordinates? = dragged?.let(slots::get)?.coordinates?.takeIf { it.isAttached }?.parentLayoutCoordinates

    private fun LayoutCoordinates.fromRoot(y: Float) = localPositionOf(findRootCoordinates(), Offset(0f, y)).y

    /** The slots in the present order, or null while a new entry is not placed yet. */
    private fun row(): List<Slot>? = keys.map { slots[it]?.takeIf { slot -> slot.seenMoves >= 0 } ?: return null }

    private fun follow() {
        val key = dragged ?: return
        val row = row() ?: return
        val own = slot(key)
        val start = row.minOf { it.top }
        val end = row.maxOf { it.top + it.height }
        dragTop = held(finger - grab, start, end - own.height)

        // Counted and not measured: several events may come before the next layout.
        val gap = if (row.size < 2) 0f else (end - start - row.sumOf { it.height.toDouble() }.toFloat()) / (row.size - 1)
        var next = start
        val tops = row.map { slot -> next.also { next += slot.height + gap } }
        val from = row.indexOf(own)
        val to = targetIndex(tops, row.map { it.height }, from, dragTop + own.height / 2, with(density) { Slack.toPx() })
        if (to == from) return
        items = items.toMutableList().apply { add(to, removeAt(from)) }
        moves++
        haptic?.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    private fun held(top: Float, first: Float, last: Float): Float {
        val most = with(density) { Beyond.toPx() }
        fun less(way: Float) = most * way / (way + most)
        return if (top < first) first - less(first - top) else if (top > last) last + less(top - last) else top
    }

    /** How fast the list has to scroll, in pixels per second: only where a part of it is hidden. */
    private fun scrollSpeed(): Float = with(density) {
        val list = list()
        val row = row()
        if (scroll == null || list == null || row == null) return 0f
        val root = list.findRootCoordinates()
        val seen = root.localBoundingBoxOf(list)
        val top = seen.top.coerceAtLeast(0f)
        val bottom = seen.bottom.coerceAtMost(root.size.height.toFloat())
        val first = root.localPositionOf(list, Offset(0f, row.minOf { it.top })).y
        val last = root.localPositionOf(list, Offset(0f, row.maxOf { it.top + it.height })).y
        val edge = ScrollEdge.toPx().coerceAtMost((bottom - top) / 3)
        if (edge <= 0f) return 0f
        // Not before the finger goes there: an entry may be taken at the edge.
        val way = fingerInRoot - takenAt
        val far = ScrollAfter.toPx()
        val up = if (way < -far && first < top - .5f) ((top + edge - fingerInRoot) / edge).coerceIn(0f, 1f) else 0f
        val down = if (way > far && last > bottom + .5f) ((fingerInRoot - bottom + edge) / edge).coerceIn(0f, 1f) else 0f
        (down * down - up * up) * ScrollSpeed.toPx()
    }

    private suspend fun scrollAlong() {
        var time = withFrameNanos { it }
        var rest = 0f
        while (true) {
            val now = withFrameNanos { it }
            val speed = scrollSpeed()
            if (speed == 0f) return
            rest += speed * ((now - time) / 1e9f).coerceAtMost(.05f)
            time = now
            // Whole pixels, as the list moves by those: the entry stays exactly under the finger.
            val step = rest.roundToInt()
            if (step == 0) continue
            rest -= step
            val done = scroll?.dispatchRawDelta(step.toFloat()) ?: 0f
            if (done == 0f) return
            finger += done
            follow()
        }
    }

    // ---- without a finger ----

    internal fun canMove(key: Any, by: Int) = dragged == null && keys.indexOf(key).let { it >= 0 && it + by in items.indices }

    internal fun move(key: Any, by: Int): Boolean {
        if (!canMove(key, by)) return false
        before = keys
        val from = before.indexOf(key)
        items = items.toMutableList().apply { add(from + by, removeAt(from)) }
        moves++
        report()
        scope.launch {
            // Its new place is known after the next layout.
            repeat(2) { withFrameNanos {} }
            slots[key]?.view?.bringIntoView()
        }
        return true
    }
}

/**
 * Lets the person order [items]. [onDone] gets the new order once, when an entry is put down at another place. [scroll] is what
 * the list is in: it moves along at its edges.
 */
@Composable
fun <T : Any> rememberReorder(items: List<T>, key: (T) -> Any, scroll: ScrollableState? = null, onDone: (List<T>) -> Unit): ReorderState<T> {
    val scope = rememberCoroutineScope()
    val state = remember { ReorderState(key, scope) }
    state.onDone = onDone
    state.scroll = scroll
    state.density = LocalDensity.current
    state.reduced = LocalReducedMotion.current
    state.haptic = LocalHapticFeedback.current
    state.update(items)
    return state
}

/** An entry of the list: it makes room for the others and lifts under the finger. First in the chain, before its ground. */
@Composable
fun <T : Any> Modifier.reorderItem(state: ReorderState<T>, key: Any): Modifier {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val lifted = state.dragged == key
    val size: AnimationSpec<Float> = if (reduced) snap() else if (lifted) PrudiiMotion.bounce() else PrudiiMotion.room()
    val lift = animateFloatAsState(if (lifted && !reduced) 1f else 0f, size, label = "lift")
    val shade = animateFloatAsState(if (lifted) 1f else 0f, tween(if (reduced) FADE_MILLIS else SHADE_MILLIS), label = "shade")
    val ground = LocalMailColors.current.menu
    val line = if (scheme.isDark) scheme.outline.copy(alpha = .5f) else ShadowColor.copy(alpha = .06f)
    DisposableEffect(state, key) { onDispose { state.forget(key) } }
    return bringIntoViewRequester(state.requester(key))
        .layout { measurable, constraints ->
            val part = measurable.measure(constraints)
            layout(part.width, part.height) {
                coordinates?.let { state.placed(key, it, part.height) }
                part.placeWithLayer(0, 0, state.depth(key)) {
                    translationY = state.offset(key)
                    scaleX = 1f + LIFTED * lift.value
                    scaleY = scaleX
                    shadowElevation = 12.dp.toPx() * shade.value
                    shape = LiftShape
                    ambientShadowColor = ShadowColor
                    spotShadowColor = ShadowColor
                }
            }
        }
        .drawBehind {
            if (shade.value == 0f) return@drawBehind
            val round = CornerRadius(14.dp.toPx())
            drawRoundRect(ground, cornerRadius = round, alpha = shade.value)
            drawRoundRect(line, cornerRadius = round, style = Stroke(1.dp.toPx()), alpha = line.alpha * shade.value)
        }
}

/**
 * The handle of an entry: drags at once, moves it with the arrow keys and offers both ways to a screen reader. It has to be
 * at least 48 dp large.
 */
@Composable
fun <T : Any> Modifier.reorderHandle(state: ReorderState<T>, key: Any, labels: ReorderLabels): Modifier {
    val here = remember { Here() }
    var focused by remember { mutableStateOf(false) }
    val ring = MaterialTheme.colorScheme.primary
    val place = state.placeOf(key)
    return onPlaced { here.coordinates = it }
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
            val by = when (event.key) {
                Key.DirectionUp -> -1
                Key.DirectionDown -> 1
                else -> return@onKeyEvent false
            }
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            // At the end of the list the focus may go on, but not from a key that is still held.
            state.move(key, by) || event.nativeKeyEvent.repeatCount > 0
        }
        .focusable()
        .semantics(mergeDescendants = true) {
            contentDescription = labels.handle
            if (place >= 0) stateDescription = labels.place(place + 1, state.items.size)
            customActions = buildList {
                if (place > 0) add(CustomAccessibilityAction(labels.up) { state.move(key, -1) })
                if (place in 0 until state.items.lastIndex) add(CustomAccessibilityAction(labels.down) { state.move(key, 1) })
            }
        }
        .pointerInput(state, key) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!state.start(key, here.inRoot(down.position))) return@awaitEachGesture
                down.consume()
                follow(state, key, here, down.id)
            }
        }
        .drawBehind {
            if (focused) drawRoundRect(ring, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(2.dp.toPx()))
        }
}

/** Lifts the entry when it is held. Until then the list scrolls; after it the touch opens nothing. [onStart] tells that it lifts. */
@Composable
fun <T : Any> Modifier.reorderLongPress(state: ReorderState<T>, key: Any, onStart: () -> Unit): Modifier {
    val here = remember { Here() }
    val start by rememberUpdatedState(onStart)
    return onPlaced { here.coordinates = it }
        .pointerInput(state, key) {
            awaitEachGesture {
                // Before the row consumes it for its click, but after a list that stops scrolling with this touch.
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                var last = down.position
                // Ends early when the finger leaves or goes its own way.
                val left = withTimeoutOrNull(HOLD_MILLIS) {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) break
                        // The first touch itself comes by again here, consumed by the row.
                        if (change.isConsumed && change.previousPressed) break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        last = change.position
                    }
                }
                if (left != null || !state.start(key, here.inRoot(last))) return@awaitEachGesture
                start()
                follow(state, key, here, down.id)
            }
        }
}

/** Where a modifier is, for a finger in the root: the entry moves under it. */
private class Here {
    var coordinates: LayoutCoordinates? = null

    fun inRoot(position: Offset): Float = coordinates?.takeIf { it.isAttached }?.localToRoot(position)?.y ?: position.y
}

/** Until the finger leaves. All is consumed before anybody else sees it. */
private suspend fun <T : Any> AwaitPointerEventScope.follow(state: ReorderState<T>, key: Any, here: Here, finger: PointerId) {
    var dropped = false
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == finger } ?: return
            // A gesture taken away by the system ends with a change that is consumed already.
            val broken = change.isConsumed
            event.changes.forEach { it.consume() }
            if (broken) return
            state.drag(key, here.inRoot(change.position), change.uptimeMillis)
            if (!change.pressed) {
                dropped = true
                return
            }
        }
    } finally {
        if (dropped) state.drop(key) else state.cancel(key)
    }
}
