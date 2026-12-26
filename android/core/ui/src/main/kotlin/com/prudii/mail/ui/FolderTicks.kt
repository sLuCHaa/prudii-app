package com.prudii.mail.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

enum class TickPhase { STILL, RUNNING, FAILED }

private const val PART_MILLIS = 200
private val TickHeight = 6.dp
private val TickGap = 2.dp
private val LeastTick = 4.dp

/** The part of a tick the light takes, and between which places it runs: it comes in from outside. */
private const val TICK_LIGHT = .6f
private const val LIGHT_FROM = -.18f
private const val LIGHT_TO = .58f

/** Null: too narrow for ticks, so one bar is drawn. */
internal fun tickWidth(width: Float, count: Int, gap: Float, least: Float): Float? =
    if (count <= 0) null else ((width - gap * (count - 1)) / count).takeIf { it >= least }

/**
 * One tick for each folder. [part]: how much of the current one is there; null: the light runs. Silent: the words beside it
 * say the same. All of it is one node, and what moves is only read while drawing.
 */
@Composable
fun FolderTicks(done: Int, count: Int, part: Float?, phase: TickPhase, color: Color, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val track = scheme.onSurface.copy(alpha = if (scheme.isDark) .14f else .1f)
    val error = scheme.error
    val still = LocalReducedMotion.current
    val open = done < count
    val lit = open && part == null && phase == TickPhase.RUNNING

    // What is there when the ticks appear just stands there; the tick of a later folder starts empty.
    val first = remember { done }
    val fill = remember(done) { Animatable(if (done == first) (part ?: 0f).coerceIn(0f, 1f) else 0f) }
    LaunchedEffect(fill, part, still) {
        val goal = (part ?: 0f).coerceIn(0f, 1f)
        if (goal > fill.value) {
            if (still) fill.snapTo(goal) else fill.animateTo(goal, tween(PART_MILLIS, easing = PrudiiMotion.Out))
        }
    }
    var light by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lit, still) {
        if (lit && !still) while (true) withInfiniteAnimationFrameMillis { light = lightAt(it) }
    }

    Spacer(
        modifier.clearAndSetSemantics {}.fillMaxWidth().height(TickHeight).drawWithCache {
            val gap = TickGap.toPx()
            val wide = tickWidth(size.width, count, gap, LeastTick.toPx())
            val finished = Path()
            val current = Path()
            val rest = Path()
            if (wide == null) {
                current.addTick(Rect(Offset.Zero, size), true, true, 3.dp.toPx(), 2.dp.toPx())
            } else {
                for (i in 0 until count) {
                    val into = if (i < done) finished else if (i == done) current else rest
                    into.addTick(Rect(Offset(i * (wide + gap), 0f), Size(wide, size.height)), i == 0, i == count - 1, 3.dp.toPx(), 2.dp.toPx())
                }
            }
            // Where the current folder lies. In the bar, the light has the whole rest.
            val whole = count.coerceAtLeast(1)
            val step = wide ?: (size.width / whole)
            val from = if (wide != null) done * (wide + gap) else done.coerceIn(0, whole) * step
            val draw: DrawScope.() -> Unit = {
                drawPath(rest, track)
                drawPath(current, track)
                drawPath(finished, color)
                if (wide == null || open) clipPath(current) {
                    if (wide == null) drawRect(color, size = Size(from, size.height))
                    if (open && phase == TickPhase.FAILED) {
                        drawRect(error, Offset(from, 0f), Size(maxOf(step, LeastTick.toPx()), size.height))
                    } else if (open) {
                        val filled = step * fill.value
                        drawRect(color, Offset(from, 0f), Size(filled, size.height))
                        if (lit) {
                            val start = if (wide != null) from else from + filled
                            drawLight(color, start, wide ?: (size.width - start), if (still) null else light)
                        }
                    }
                }
            }
            onDrawBehind { if (layoutDirection == LayoutDirection.Rtl) scale(-1f, 1f, block = draw) else draw() }
        },
    )
}

/** [at]: where the light is; null if nothing may move. */
private fun DrawScope.drawLight(color: Color, start: Float, way: Float, at: Float?) {
    if (at == null) return drawRect(color, Offset(start, 0f), Size(way, size.height), alpha = .5f)
    val left = start + way * lerp(LIGHT_FROM, LIGHT_TO, at)
    val none = color.copy(alpha = 0f)
    drawRect(
        Brush.horizontalGradient(listOf(none, color, none), left, left + way * TICK_LIGHT),
        Offset(left, 0f), Size(way * TICK_LIGHT, size.height),
    )
}

private fun Path.addTick(place: Rect, first: Boolean, last: Boolean, outer: Float, inner: Float) {
    val left = CornerRadius(if (first) outer else inner)
    val right = CornerRadius(if (last) outer else inner)
    addRoundRect(RoundRect(place, left, right, right, left))
}
