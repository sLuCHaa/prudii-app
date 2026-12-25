package com.prudii.mail.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** From this font size on, choices stand below each other: beside each other their words would not fit. */
private const val LARGE_FONT = 1.3f

/** The number of the chosen part, on its way from the one before. */
@Composable
private fun wayTo(index: Int): State<Float> =
    animateFloatAsState(index.toFloat(), if (LocalReducedMotion.current || index < 0) snap() else PrudiiMotion.room(.002f), label = "chosen")

/**
 * A few short choices beside each other; below each other with a large font or when a word does not fit. [label] is spoken for
 * the whole.
 */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, label: String, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale >= LARGE_FONT
    val index = options.indexOfFirst { it.first == selected }
    val way = wayTo(index)
    val shape = RoundedCornerShape(11.dp)
    Layout(
        content = {
            Box(
                if (index < 0) Modifier
                else if (scheme.isDark) Modifier.background(scheme.onSurface.copy(alpha = .13f), shape)
                else Modifier.shadow(2.dp, shape).background(scheme.card, shape),
            )
            for ((value, text) in options) {
                val on = value == selected
                val ink by animateColorAsState(
                    if (on) scheme.onSurface else scheme.onSurfaceVariant,
                    tween(if (LocalReducedMotion.current) FADE_MILLIS else 130), label = "ink",
                )
                Box(
                    Modifier.clip(shape).selectable(on, role = Role.RadioButton) { onSelect(value) }.padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text, color = ink, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelLarge.copy(lineHeight = 18.sp, fontFeatureSettings = "tnum"),
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.selectableGroup()
            .background(scheme.onSurface.copy(alpha = .06f), RoundedCornerShape(14.dp)),
    ) { measurables, constraints ->
        // The ground of a choice is 44 dp high; what can be touched reaches over the edge to more than 48.
        val edge = 4.dp.roundToPx()
        val choices = measurables.drop(1)
        val inside = constraints.maxWidth - 2 * edge
        val beside = inside / choices.size.coerceAtLeast(1)
        val stacked = large || choices.any { it.minIntrinsicWidth(Constraints.Infinity) > beside }
        val width = if (stacked) inside else beside
        val height = maxOf(44.dp.roundToPx(), choices.maxOfOrNull { it.minIntrinsicHeight(width) } ?: 0)
        val ground = measurables.first().measure(Constraints.fixed(width, height))
        val touch = if (stacked) maxOf(height, 48.dp.roundToPx()) else height + 2 * edge
        val parts = choices.map { it.measure(Constraints.fixed(width, touch)) }
        layout(constraints.maxWidth, if (stacked) 2 * edge + touch * parts.size else touch) {
            val at = way.value
            if (at >= 0f) {
                if (stacked) ground.placeRelative(edge, edge + (touch - height) / 2 + (at * touch).roundToInt())
                else ground.placeRelative(edge + (at * width).roundToInt(), edge)
            }
            parts.forEachIndexed { i, part ->
                if (stacked) part.placeRelative(edge, edge + i * touch) else part.placeRelative(edge + i * width, 0)
            }
        }
    }
}

/** One of several things to choose from. [tag] is a short word behind the title, [font] the font the title is written in. */
data class Option<T>(
    val value: T,
    val title: String,
    val text: String? = null,
    val tag: String? = null,
    @param:DrawableRes val icon: Int? = null,
    val font: FontFamily? = null,
)

/** Choices below each other, with room for a text each. Belongs into a card. */
@Composable
fun <T> OptionList(options: List<Option<T>>, selected: T, onSelect: (T) -> Unit) {
    val way = wayTo(options.indexOfFirst { it.value == selected })
    RowStack(Modifier.selectableGroup(), MaterialTheme.colorScheme.primaryContainer, { way.value }) {
        for (option in options) {
            val on = option.value == selected
            RowBody(
                option.title, option.text, null, { Disc(on) }, null, on, true,
                Modifier.clip(MaterialTheme.shapes.large).selectable(on, role = Role.RadioButton) { onSelect(option.value) },
                font = option.font, tag = option.tag, atTop = option.text != null,
            ) {}
        }
    }
}

/** The hook of what is chosen: there with a bounce. */
@Composable
internal fun Check(on: Boolean, tint: Color, modifier: Modifier = Modifier) {
    val reduced = LocalReducedMotion.current
    val size by animateFloatAsState(if (on || reduced) 1f else .3f, if (reduced) snap() else PrudiiMotion.bounce(), label = "check")
    val seen by animateFloatAsState(if (on) 1f else 0f, tween(70), label = "check seen")
    Icon(
        painterResource(PrudiiIcons.Selected), null,
        modifier.graphicsLayer {
            scaleX = size
            scaleY = size
            alpha = seen
        },
        tint = tint,
    )
}

@Composable
private fun Disc(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val fade = tween<Color>(if (LocalReducedMotion.current) FADE_MILLIS else 110)
    val ground by animateColorAsState(if (on) scheme.primary else scheme.primary.copy(alpha = 0f), fade, label = "disc")
    val edge by animateColorAsState(if (on) scheme.primary else scheme.outline, fade, label = "disc edge")
    Box(
        Modifier.size(22.dp).background(ground, CircleShape).border(2.dp, edge, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Check(on, scheme.onPrimary, Modifier.size(14.dp)) }
}

/** A colour to choose; [name] is what is spoken. */
data class ColorChoice(val color: Color, val name: String)

private const val COLORS_IN_ROW = 5

/** Colours as circles, five in a row. [selected] and what [onSelect] gets are places in [colors]. */
@Composable
fun ColorCircles(colors: List<ColorChoice>, selected: Int?, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        colors.indices.chunked(COLORS_IN_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                for (i in row) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ColorCircle(colors[i], i == selected) { onSelect(i) }
                }
                if (row.size < COLORS_IN_ROW) Spacer(Modifier.weight((COLORS_IN_ROW - row.size).toFloat()))
            }
        }
    }
}

@Composable
private fun ColorCircle(choice: ColorChoice, on: Boolean, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val corner by animateDpAsState(if (on) 12.dp else 17.dp, if (reduced) snap() else PrudiiMotion.room(), label = "corner")
    val ring by animateFloatAsState(if (on) 1f else 0f, tween(if (reduced) FADE_MILLIS else 130), label = "ring")
    Box(
        Modifier.size(48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = choice.name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(34.dp).drawBehind {
                if (ring > 0f) {
                    val width = 2.5.dp.toPx()
                    val out = 5.5.dp.toPx() - width / 2
                    drawRoundRect(
                        choice.color, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out),
                        CornerRadius(corner.toPx() + out), Stroke(width), ring,
                    )
                }
            }.background(choice.color, RoundedCornerShape(corner)),
            contentAlignment = Alignment.Center,
        ) { Check(on, inkOn(choice.color), Modifier.size(18.dp)) }
    }
}
