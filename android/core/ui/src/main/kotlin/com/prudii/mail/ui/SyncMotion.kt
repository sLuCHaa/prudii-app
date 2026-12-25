package com.prudii.mail.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import java.text.NumberFormat

/** One turn of the arrows, and one way of the light along the line. */
private const val TURN_MILLIS = 950f
private const val WAY_MILLIS = 1_000L

private const val RUN_UP_MILLIS = 230f
private const val RUN_OUT_MILLIS = 450

/** One fetch may follow another; the arrows do not stop in between. */
private const val GRACE_MILLIS = 120L
private const val PRESS_MILLIS = 67
private const val TINT_MILLIS = 100
private const val FILL_MILLIS = 230
private const val EDGE_MILLIS = 200
private const val REDUCED_MILLIS = 80
private const val SWEEP_MILLIS = 670
private const val CHIP_IN = 130f
private const val CHIP_OUT = 200f

/** The part of the line the light takes. */
private const val LIGHT = .34f
private val EdgeHeight = 3.dp
private val InOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
private val EaseOut = CubicBezierEasing(0f, 0f, .58f, 1f)
private val RunOut = Easing { 1 - (1 - it) * (1 - it) * (1 - it) }

/** Where the light is, 0..1, there and back. All lines share the clock, so they move as one. */
internal fun lightAt(millis: Long): Float {
    val at = (millis % (2 * WAY_MILLIS)) / WAY_MILLIS.toFloat()
    return InOut.transform(if (at > 1) 2 - at else at)
}

/** Where the arrows come to rest: they look the same after half a turn, and always have some way to run out. */
internal fun restAfter(angle: Float): Float = (kotlin.math.ceil((angle + 60) / 180) * 180)

private class Spin {
    var angle by mutableFloatStateOf(0f)
    var upFor = 0f
    private var last = 0L

    fun start() {
        last = 0L
    }

    fun step(now: Long) {
        val passed = if (last == 0L) 0f else (now - last).toFloat()
        last = now
        upFor = (upFor + passed).coerceAtMost(RUN_UP_MILLIS)
        val speed = upFor / RUN_UP_MILLIS
        angle = (angle + 360 * passed / TURN_MILLIS * speed * speed) % 360
    }
}

/** The arrows: they gain speed, turn while [turns], and run out to a rest. Without movement, only the colour tells it. */
@Composable
fun SyncIcon(turns: Boolean, contentDescription: String?, modifier: Modifier = Modifier, rest: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val reduced = LocalReducedMotion.current
    val spin = remember { Spin() }
    LaunchedEffect(turns, reduced) {
        spin.start()
        if (reduced) {
            spin.angle = 0f
            spin.upFor = 0f
        } else if (turns) {
            while (true) withInfiniteAnimationFrameMillis(spin::step)
        } else if (spin.upFor > 0f) {
            var end = 0L
            var now = 0L
            while (end == 0L || now < end) withInfiniteAnimationFrameMillis {
                if (end == 0L) end = it + GRACE_MILLIS
                now = it
                spin.step(it)
            }
            spin.upFor = 0f
            animate(spin.angle, restAfter(spin.angle), animationSpec = tween(RUN_OUT_MILLIS, easing = RunOut)) { value, _ -> spin.angle = value }
            spin.angle = 0f
        }
    }
    val tint by animateColorAsState(if (turns) MaterialTheme.colorScheme.primary else rest, tween(if (reduced) REDUCED_MILLIS else TINT_MILLIS), label = "sync tint")
    Icon(painterResource(PrudiiIcons.Refresh), contentDescription, modifier.graphicsLayer { rotationZ = spin.angle }, tint)
}

/** Fetches. Gives way under the finger and springs back. */
@Composable
fun SyncButton(turns: Boolean, contentDescription: String, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val size = remember { Animatable(1f) }
    var hits by remember { mutableIntStateOf(0) }
    LaunchedEffect(hits) {
        if (hits == 0 || reduced) return@LaunchedEffect
        size.animateTo(.8f, tween(PRESS_MILLIS, easing = PrudiiMotion.Out))
        size.animateTo(1f, PrudiiMotion.bounce())
    }
    IconButton({ hits++; onClick() }) {
        SyncIcon(turns, contentDescription, Modifier.graphicsLayer { scaleX = size.value; scaleY = size.value })
    }
}

/** The moving parts of one segment. Read only while drawing. */
private class SegmentMotion(val at: State<Float>, val fill: State<Float>, val glow: State<Float>)

@Composable
private fun rememberSegment(phase: SyncPhase?): SegmentMotion {
    val reduced = LocalReducedMotion.current
    val running = phase == SyncPhase.RUNNING
    val at = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running, reduced) {
        if (running && !reduced) while (true) withInfiniteAnimationFrameMillis { at.floatValue = lightAt(it) }
    }
    // The light grows from where it is until it fills the line.
    val spec = if (running || reduced) snap<Float>() else tween(FILL_MILLIS, easing = PrudiiMotion.Out)
    val fill = animateFloatAsState(if (phase == null || running) 0f else 1f, spec, label = "sync fill")
    val glow = animateFloatAsState(if (phase == SyncPhase.DONE) 1f else 0f, spec, label = "sync glow")
    return remember(at, fill, glow) { SegmentMotion(at, fill, glow) }
}

private fun Color.brighter() = copy(red = (red * 1.45f).coerceAtMost(1f), green = (green * 1.45f).coerceAtMost(1f), blue = (blue * 1.45f).coerceAtMost(1f))

private fun DrawScope.drawSegment(motion: SegmentMotion, phase: SyncPhase, color: Color, error: Color, still: Boolean, from: Offset, size: Size, alpha: Float) {
    val round = CornerRadius(size.height / 2)
    if (phase == SyncPhase.RUNNING && still) return drawRoundRect(color, from, size, round, alpha = alpha * .5f)
    val fill = motion.fill.value
    val glow = motion.glow.value
    var left = lerp(motion.at.value * (1 - LIGHT), 0f, fill) * size.width
    var right = lerp(motion.at.value * (1 - LIGHT) + LIGHT, 1f, fill) * size.width
    if (layoutDirection == LayoutDirection.Rtl) left = (size.width - right).also { right = size.width - left }
    val place = Offset(from.x + left, from.y)
    val part = Size(right - left, size.height)
    val failed = phase == SyncPhase.FAILED
    val body = if (failed) lerp(color, error, fill) else lerp(color, color.brighter(), glow)
    // Rings that add up to a soft edge: a real blur would cost a layer of its own.
    if (glow > 0f) for (ring in 1..7) {
        val out = ring * .9.dp.toPx()
        drawRoundRect(
            color, place - Offset(out, out), Size(part.width + 2 * out, part.height + 2 * out), CornerRadius(size.height / 2 + out),
            alpha = alpha * glow * .045f,
        )
    }
    val strength = alpha * if (failed) lerp(1f, .75f, fill) else 1f
    if (fill >= 1f) drawRoundRect(body, place, part, round, alpha = strength)
    else {
        val end = body.copy(alpha = fill)
        drawRoundRect(Brush.horizontalGradient(listOf(end, body, end), place.x, place.x + part.width), place, part, round, alpha = strength)
    }
}

@Composable
private fun edgeAlpha(on: Boolean) = animateFloatAsState(if (on) 1f else 0f, tween(if (LocalReducedMotion.current) REDUCED_MILLIS else EDGE_MILLIS), label = "sync edge")

/**
 * The edge of light under the title: a segment for each account that is being fetched, in the order of [colors]. The light
 * runs along it; at the end it fills the segment and lights up, or turns red. Keeps its height, so that nothing below moves.
 */
@Composable
fun SyncEdge(line: SyncLine, colors: Map<String, Color>, modifier: Modifier = Modifier) {
    val segments = line.segments(colors.keys)
    // While it fades, the last ones stay.
    val last = remember { arrayOf(emptyList<LineSegment>()) }
    if (segments.isNotEmpty()) last[0] = segments
    val alpha = edgeAlpha(segments.isNotEmpty())
    val seen by remember { derivedStateOf { alpha.value > 0f } }
    if (!seen && segments.isEmpty()) return Spacer(modifier.fillMaxWidth().height(EdgeHeight))
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)
    val error = MaterialTheme.colorScheme.error
    val still = LocalReducedMotion.current
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(4.dp)) {
        for ((id, phase) in last[0]) key(id) {
            val motion = rememberSegment(phase)
            val color = colors[id] ?: MaterialTheme.colorScheme.primary
            Spacer(Modifier.weight(1f).height(EdgeHeight).drawBehind {
                drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2), alpha = alpha.value)
                drawSegment(motion, phase, color, error, still, Offset.Zero, size, alpha.value)
            })
        }
    }
}

/** The same light at the lower edge of the row of an account, without a ground. */
@Composable
fun Modifier.syncTrace(line: SyncLine, id: String, color: Color, start: Dp, end: Dp): Modifier {
    val phase = line.phase(id)
    val last = remember(id) { arrayOf(SyncPhase.IDLE) }
    if (phase != null) last[0] = phase
    val alpha = edgeAlpha(phase != null)
    val seen by remember { derivedStateOf { alpha.value > 0f } }
    val drawn = last[0].takeIf { seen || phase != null }
    val motion = rememberSegment(drawn)
    val error = MaterialTheme.colorScheme.error
    val still = LocalReducedMotion.current
    if (drawn == null) return this
    return drawWithContent {
        drawContent()
        val high = 2.dp.toPx()
        val left = (if (layoutDirection == LayoutDirection.Rtl) end else start).toPx()
        drawSegment(motion, drawn, color, error, still, Offset(left, size.height - high), Size(size.width - start.toPx() - end.toPx(), high), alpha.value * .9f)
    }
}

/** What the fetch of an account has just brought, "+3" or a tick; goes by itself. The words stand elsewhere. */
@Composable
fun SyncChip(line: SyncLine, id: String, color: Color, modifier: Modifier = Modifier) {
    val count = line.chip(id) ?: return
    val still = LocalReducedMotion.current
    key(line.endOf(id)) {
        val passed = remember { Animatable(0f) }
        LaunchedEffect(Unit) { if (!still) passed.animateTo(CHIP_MILLIS.toFloat(), tween(CHIP_MILLIS.toInt(), easing = LinearEasing)) }
        Text(
            if (count > 0) "+${NumberFormat.getIntegerInstance().format(count)}" else "✓",
            modifier.clearAndSetSemantics {}.graphicsLayer {
                if (still) return@graphicsLayer
                val come = PrudiiMotion.Out.transform((passed.value / CHIP_IN).coerceAtMost(1f))
                alpha = minOf(come, ((CHIP_MILLIS - passed.value) / CHIP_OUT).coerceIn(0f, 1f))
                translationY = (1 - come) * 3.dp.toPx()
            },
            color = color,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        )
    }
}

/** The last fetch of an account failed. */
@Composable
fun SyncTrouble(contentDescription: String, modifier: Modifier = Modifier) =
    Icon(painterResource(PrudiiIcons.Warning), contentDescription, modifier.size(16.dp), MaterialTheme.colorScheme.error)

/** A light goes over the letters whenever a fetch brought new mail. */
@Composable
fun Modifier.arrivalSweep(line: SyncLine): Modifier {
    if (LocalReducedMotion.current) return this
    val count = line.arrivals
    val part = remember { Animatable(1f) }
    val seen = remember { intArrayOf(count) }
    LaunchedEffect(count) {
        if (count == seen[0]) return@LaunchedEffect
        seen[0] = count
        part.snapTo(0f)
        part.animateTo(1f, tween(SWEEP_MILLIS, easing = EaseOut))
    }
    val on by remember { derivedStateOf { part.value < 1f } }
    val light = lerp(Color.White, MaterialTheme.colorScheme.primary, .75f)
    if (!on) return this
    // Only while it runs: the letters need a layer of their own to be coloured.
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val middle = lerp(-.5f, 1.5f, part.value) * size.width
        val half = .45f * size.width
        val none = light.copy(alpha = 0f)
        drawRect(
            Brush.linearGradient(listOf(none, light, none), Offset(middle - half, 0f), Offset(middle + half, size.height / 2)),
            blendMode = BlendMode.SrcAtop,
        )
    }
}
