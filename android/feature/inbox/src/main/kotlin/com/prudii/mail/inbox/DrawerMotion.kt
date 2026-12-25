package com.prudii.mail.inbox

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

internal val DrawerWidth = 320.dp

/** How long the drawer stays after a choice, so that the mark is seen to go there. */
internal const val DRAWER_STAYS = 170L

private const val CLOSE_MILLIS = 200
private val ListWay = 28.dp

private val EntryWay = 14.dp
private const val ENTRY_MILLIS = 220
private const val ENTRY_AFTER = 40
private const val ENTRY_STEP = 16

/** The last entries of a long menu start together. */
private const val ENTRY_LATEST = 300
private const val ENTRIES_END = ENTRY_LATEST + ENTRY_MILLIS

/** How far the entries of the drawer have come in, one after the other. */
internal class EntriesMotion {
    /** In milliseconds since the drawer began to open. */
    val time = Animatable(ENTRIES_END.toFloat())

    fun part(index: Int): Float {
        val start = (ENTRY_AFTER + ENTRY_STEP * index).coerceAtMost(ENTRY_LATEST)
        return PrudiiMotion.Out.transform(((time.value - start) / ENTRY_MILLIS).coerceIn(0f, 1f))
    }
}

/** The way an entry still has to go when it has come in by [part]; it follows the drawer. */
internal fun Density.entryShift(part: Float, direction: LayoutDirection): Float =
    EntryWay.toPx() * (part - 1f) * if (direction == LayoutDirection.Rtl) -1 else 1

/** Null where nothing may move. */
@Composable
internal fun rememberEntriesMotion(drawer: DrawerState): EntriesMotion? {
    if (LocalReducedMotion.current) return null
    val entries = remember(drawer) { EntriesMotion() }
    LaunchedEffect(entries) {
        // A drawer that is open already, after a turn of the screen, has all its entries.
        var before = drawer.currentValue == DrawerValue.Open
        // The finger may pull it out without ever choosing "open".
        snapshotFlow { !drawer.isClosed || drawer.targetValue == DrawerValue.Open || drawer.isAnimationRunning }.collectLatest { open ->
            if (!open) entries.time.snapTo(0f)
            else if (!before) entries.time.animateTo(ENTRIES_END.toFloat(), tween(ENTRIES_END, easing = LinearEasing))
            before = open
        }
    }
    return entries
}

/** Entry number [index] of the drawer comes in after those before it. */
@Composable
internal fun Modifier.comesInWith(entries: EntriesMotion?, index: Int): Modifier {
    if (entries == null) return this
    val direction = LocalLayoutDirection.current
    return graphicsLayer {
        val part = entries.part(index)
        alpha = part
        translationX = entryShift(part, direction)
    }
}

/** What lies beside the drawer makes a little room for it, also under the finger. */
@Composable
internal fun Modifier.makesWayFor(drawer: DrawerState): Modifier {
    if (LocalReducedMotion.current) return this
    // Mirrored by the layout in right-to-left languages.
    return offset {
        val at = drawer.currentOffset
        val open = if (at.isNaN()) 0f else (1f + at / DrawerWidth.toPx()).coerceIn(0f, 1f)
        IntOffset((ListWay.toPx() * open).roundToInt(), 0)
    }
}

/** The drawer opens with our spring. Its own "open" takes Material's, which cannot be changed from outside. */
@Suppress("DEPRECATION")
internal suspend fun DrawerState.comeIn() = animateTo(DrawerValue.Open, PrudiiMotion.fast())

@Suppress("DEPRECATION")
internal suspend fun DrawerState.goAway() = animateTo(DrawerValue.Closed, tween(CLOSE_MILLIS, easing = PrudiiMotion.Accelerate))
