package com.prudii.mail.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp

/** The heading above a card. [first]: it stands right below the title of the page. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SectionLabel(text: String, first: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    // A button beside the text goes below it when the two do not fit (large type), instead of breaking the word.
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = if (first) 0.dp else if (trailing == null) 22.dp else 12.dp, bottom = if (trailing == null) 8.dp else 0.dp),
        verticalArrangement = Arrangement.Center,
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, Modifier.then(if (trailing == null) Modifier else Modifier.weight(1f, fill = false)).semantics { heading() }, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
        )
        trailing?.invoke()
    }
}

/** What stands before the text of a part; the line between two parts starts where their text does. */
internal enum class Lead(val line: Dp) { NONE(16.dp), ICON(54.dp), CIRCLE(66.dp) }

private data class Place(val top: Int, val height: Int, val lead: Lead)

/**
 * Parts below each other with a line between them; parts without height count as not there. [mark] is a ground in [markColor]
 * behind the part of that number, between two parts while it moves; below 0 there is none.
 */
@Composable
internal fun RowStack(modifier: Modifier = Modifier, markColor: Color = Color.Unspecified, mark: () -> Float = { -1f }, content: @Composable () -> Unit) {
    var places by remember { mutableStateOf(emptyList<Place>()) }
    val line = MaterialTheme.colorScheme.outlineVariant
    Layout(content, modifier.fillMaxWidth().drawWithContent {
        drawMark(places, mark(), markColor)
        drawContent()
        drawLines(places, line)
    }) { measurables, constraints ->
        val own = constraints.copy(minHeight = 0)
        val parts = measurables.map { it.measure(own) }
        var y = 0
        places = parts.mapIndexed { i, part ->
            Place(y, part.height, measurables[i].layoutId as? Lead ?: Lead.NONE).also { y += part.height }
        }
        layout(constraints.maxWidth, y.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var top = 0
            for (part in parts) {
                part.placeRelative(0, top)
                top += part.height
            }
        }
    }
}

private fun ContentDrawScope.drawMark(places: List<Place>, at: Float, color: Color) {
    if (at < 0f || places.isEmpty()) return
    val from = at.toInt().coerceAtMost(places.lastIndex)
    val to = (from + 1).coerceAtMost(places.lastIndex)
    val part = at - at.toInt()
    val top = lerp(places[from].top.toFloat(), places[to].top.toFloat(), part)
    val height = lerp(places[from].height.toFloat(), places[to].height.toFloat(), part)
    drawRoundRect(color, Offset(0f, top), Size(size.width, height), CornerRadius(20.dp.toPx()))
}

private fun ContentDrawScope.drawLines(places: List<Place>, color: Color) {
    val seen = places.filter { it.height > 0 }
    val end = 16.dp.toPx()
    for (i in 1..seen.lastIndex) {
        val start = (if (seen[i].lead == seen[i - 1].lead) seen[i].lead else Lead.NONE).line.toPx()
        val left = if (layoutDirection == LayoutDirection.Rtl) end else start
        drawRect(color, Offset(left, seen[i].top.toFloat()), Size(size.width - start - end, 1.dp.toPx()), alpha = .8f)
    }
}

/** A card of rows. */
@Composable
fun RowCard(modifier: Modifier = Modifier, content: @Composable RowCardScope.() -> Unit) {
    PrudiiCard(modifier.fillMaxWidth()) { RowStack { RowCardScope.content() } }
}

/** The parts of a [RowCard]. Lines are drawn between them. */
object RowCardScope {
    /**
     * Opens something. Without [trailing] there is an arrow at the end; an empty one leaves the end free. [leading] is a circle
     * of 40 dp. [selected]: what it opens is shown beside the list. [turns]: the icon is the arrows, and what they stand for runs;
     * null for any other icon.
     */
    @Composable
    fun row(
        title: String,
        text: String? = null,
        @DrawableRes icon: Int? = null,
        leading: (@Composable () -> Unit)? = null,
        textColor: Color? = null,
        selected: Boolean = false,
        enabled: Boolean = true,
        modifier: Modifier = Modifier,
        titleColor: Color? = null,
        turns: Boolean? = null,
        trailing: (@Composable RowScope.() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        val scheme = MaterialTheme.colorScheme
        Box(modifier.layoutId(leadOf(icon, leading))) {
            RowBody(
                title, text, icon, leading, textColor, selected, enabled,
                Modifier
                    .then(if (selected) Modifier.background(scheme.primaryContainer, MaterialTheme.shapes.large).semantics { this.selected = true } else Modifier)
                    .clickable(enabled, role = Role.Button, onClick = onClick),
                titleColor = titleColor, turns = turns,
            ) {
                if (trailing != null) trailing() else {
                    Icon(painterResource(PrudiiIcons.Open), null, Modifier.size(16.dp), tint = scheme.outline)
                }
            }
        }
    }

    /** Switches something on and off; the whole row can be touched. */
    @Composable
    fun switchRow(
        title: String,
        text: String?,
        checked: Boolean,
        enabled: Boolean = true,
        @DrawableRes icon: Int? = null,
        leading: (@Composable () -> Unit)? = null,
        modifier: Modifier = Modifier,
        onChange: (Boolean) -> Unit,
    ) {
        val touch = remember { MutableInteractionSource() }
        val pressed by touch.collectIsPressedAsState()
        Box(modifier.layoutId(leadOf(icon, leading))) {
            RowBody(
                title, text, icon, leading, null, false, enabled,
                Modifier.toggleable(checked, touch, ripple(), enabled, Role.Switch, onChange),
            ) { SwitchMark(checked, pressed) }
        }
    }

    /** A choice that is ticked or not; the whole row can be touched. [tag] is a small word beside the title. */
    @Composable
    fun checkRow(
        title: String,
        text: String?,
        checked: Boolean,
        enabled: Boolean = true,
        leading: (@Composable () -> Unit)? = null,
        tag: String? = null,
        modifier: Modifier = Modifier,
        onChange: (Boolean) -> Unit,
    ) {
        Box(modifier.layoutId(leadOf(null, leading))) {
            RowBody(
                title, text, null, leading, null, false, enabled,
                Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
                tag = tag, atTop = true,
            ) { CheckMark(checked) }
        }
    }

    /** Anything else, with the edges of the card. */
    @Composable
    fun block(content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), content = content)
    }

    /** Further parts that are only there while it is [open]. */
    @Composable
    fun unfold(open: Boolean, content: @Composable RowCardScope.() -> Unit) = Unfold(open) { RowStack { RowCardScope.content() } }
}

internal fun leadOf(icon: Int?, leading: Any?) = if (leading != null) Lead.CIRCLE else if (icon != null) Lead.ICON else Lead.NONE

@Composable
internal fun rowTitle(): TextStyle = MaterialTheme.typography.titleSmall.copy(fontSize = 15.5.sp)

/** The inside of a row. [action] makes it one thing to touch and to read. */
@Composable
internal fun RowBody(
    title: String,
    text: String?,
    @DrawableRes icon: Int?,
    leading: (@Composable () -> Unit)?,
    textColor: Color?,
    selected: Boolean,
    enabled: Boolean,
    action: Modifier,
    font: FontFamily? = null,
    minHeight: Dp = 60.dp,
    tag: String? = null,
    atTop: Boolean = false,
    titleColor: Color? = null,
    turns: Boolean? = null,
    trailing: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().then(action).alpha(if (enabled || turns == true) 1f else .45f).heightIn(min = minHeight).padding(horizontal = 16.dp, vertical = if (atTop) 14.dp else 11.dp),
        verticalAlignment = if (atTop) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) leading()
        else if (turns != null) SyncIcon(turns, null, Modifier.size(24.dp))
        else if (icon != null) Icon(painterResource(icon), null, Modifier.size(24.dp), tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, style = rowTitle().let { if (font != null) it.copy(fontFamily = font) else it },
                    fontWeight = if (selected) FontWeight.SemiBold else null,
                    color = titleColor ?: if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                    autoSize = WholeWords(rowTitle().fontSize),
                )
                if (tag != null) Tag(tag)
            }
            if (text != null) Text(
                text, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall,
                fontWeight = if (textColor != null) FontWeight.Medium else null,
                color = textColor ?: if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

@Composable
private fun Tag(text: String) {
    val mail = LocalMailColors.current
    Text(
        text, Modifier.background(mail.signalContainer, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp), color = mail.signal,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp), fontWeight = FontWeight.SemiBold,
    )
}

/** The picture of a tick box; the row around it is the box. */
@Composable
internal fun CheckMark(checked: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val fade = tween<Color>(if (reduced) FADE_MILLIS else 130, easing = PrudiiMotion.Standard)
    val ground by animateColorAsState(if (checked) scheme.primary else Color.Transparent, fade, label = "box")
    val edge by animateColorAsState(if (checked) scheme.primary else scheme.outline, fade, label = "box edge")
    val shape = RoundedCornerShape(7.dp)
    Box(Modifier.size(24.dp).background(ground, shape).border(2.dp, edge, shape), contentAlignment = Alignment.Center) {
        if (checked) Icon(painterResource(PrudiiIcons.Selected), null, Modifier.size(16.dp), tint = scheme.onPrimary)
    }
}

/** The picture of a switch; the row around it is the switch. Its knob gets wider under the finger. */
@Composable
internal fun SwitchMark(checked: Boolean, pressed: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val way by animateFloatAsState(if (checked) 1f else 0f, if (reduced) snap() else PrudiiMotion.bounce(), label = "switch")
    val wide by animateDpAsState(if (pressed && !reduced) 28.dp else 24.dp, if (reduced) snap() else PrudiiMotion.fast(), label = "knob")
    val fade = tween<Color>(if (reduced) FADE_MILLIS else 130, easing = PrudiiMotion.Standard)
    val track by animateColorAsState(if (checked) scheme.primary else scheme.onSurface.copy(alpha = .25f), fade, label = "track")
    val knob by animateColorAsState(if (checked) scheme.onPrimary else if (scheme.isDark) scheme.onSurface else scheme.surface, fade, label = "knob colour")
    Canvas(Modifier.size(50.dp, 30.dp)) {
        drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
        val edge = 3.dp.toPx()
        val width = wide.toPx()
        val start = edge + (size.width - 2 * edge - width) * way
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - start - width else start
        drawRoundRect(knob, Offset(left, edge), Size(width, size.height - 2 * edge), CornerRadius(size.height / 2))
    }
}

/**
 * The first letter of an account on its colour. Silent for screen readers, also about the [problem]: the name and what is wrong
 * stand next to it. [selected] makes the corners tighter and puts a ring around it, 4.5 dp outside of [size].
 */
@Composable
fun AccountCircle(name: String, color: Int, size: Dp, problem: Boolean = false, selected: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val ground = Color(color or 0xFF000000.toInt())
    val round = if (size >= 64.dp) 22.dp else size / 2
    // Read only while drawing: the circle moves without being composed again.
    val corner = animateDpAsState(if (selected) size / 3 else round, if (reduced) snap() else PrudiiMotion.room(), label = "corner")
    val ringSize = animateFloatAsState(if (selected || reduced) 1f else .86f, if (reduced) snap() else PrudiiMotion.bounce(), label = "ring")
    val ringSeen = animateFloatAsState(if (selected) 1f else 0f, tween(if (reduced) FADE_MILLIS else 100), label = "ring seen")
    Box(
        Modifier.size(size)
            .drawWithContent {
                drawRoundRect(ground, cornerRadius = CornerRadius(corner.value.toPx()))
                drawContent()
                if (ringSeen.value > 0f) {
                    val width = 2.5.dp.toPx()
                    val out = 4.5.dp.toPx() - width / 2
                    scale(ringSize.value) {
                        drawRoundRect(
                            scheme.primary, Offset(-out, -out), Size(this.size.width + 2 * out, this.size.height + 2 * out),
                            CornerRadius(corner.value.toPx() + out), Stroke(width), ringSeen.value,
                        )
                    }
                }
                if (problem) {
                    val dot = 6.dp.toPx()
                    val x = this.size.width + 1.dp.toPx() - dot
                    val center = Offset(if (layoutDirection == LayoutDirection.Rtl) this.size.width - x else x, dot - 1.dp.toPx())
                    drawCircle(scheme.card, dot + 2.5.dp.toPx(), center)
                    drawCircle(scheme.error, dot, center)
                }
            }
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initials(name.trim().substringBefore(' '), ""),
            color = inkOn(ground),
            // From dp, so that it fits the circle at every font size.
            fontSize = with(LocalDensity.current) { (size * .38f).toSp() },
            fontWeight = FontWeight.SemiBold,
            // Not the line height of the text around: that one grows with the font and pushes the letter down.
            style = LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified),
            maxLines = 1,
        )
    }
}

/** White where it can be seen, as on the avatars; black on light colours. */
internal fun inkOn(ground: Color): Color = if (ground.luminance() > .5f) Color.Black else Color.White
