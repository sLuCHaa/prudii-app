package com.prudii.mail.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** From this width of the window on, a page stands beside a list, and choices open in a menu instead of a sheet. */
const val WIDE_DP = 840

private val PageWidth = 640.dp

/** From this width on, the column has the wide edges: no phone in the hand is as wide. */
private val RoomyWidth = 480.dp

/** How much of the title is in the bar after [scrolled] dp: nothing until 14 dp, all of it 30 dp later. */
internal fun titleInBar(scrolled: Float): Float = ((scrolled - 14f) / 30f).coerceIn(0f, 1f)

/** The column of a page: at most 640 dp, in the middle, with its edges. */
private fun Modifier.pageColumn() = layout { measurable, constraints ->
    val edge = (if (constraints.maxWidth >= RoomyWidth.roundToPx()) 28.dp else 16.dp).roundToPx()
    val width = minOf(constraints.maxWidth, PageWidth.roundToPx()) - 2 * edge
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, constraints.constrainHeight(placeable.height)) {
        placeable.placeRelative((constraints.maxWidth - width) / 2, 0)
    }
}

/**
 * The frame of a settings page. The large title is part of the page and fades into the bar while it is scrolled away; screen
 * readers find only the large one. Without [onBack] there is no arrow (beside a list). [foot] stays below the page. A page that
 * orders a list passes its own [scroll].
 */
@Composable
fun SettingsPane(
    title: String,
    onBack: (() -> Unit)?,
    backLabel: String,
    modifier: Modifier = Modifier,
    foot: (@Composable ColumnScope.() -> Unit)? = null,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    Column(modifier.fillMaxSize().background(scheme.background).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .drawBehind {
                    val line = 1.dp.toPx()
                    drawRect(
                        scheme.outlineVariant, Offset(0f, size.height - line), Size(size.width, line),
                        alpha = titleInBar(scroll.value.toDp().value),
                    )
                }
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(onBack, Modifier.size(48.dp)) { Icon(painterResource(PrudiiIcons.Back), backLabel) }
            Text(
                title,
                Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 14.dp, end = 8.dp)
                    .graphicsLayer {
                        val part = titleInBar(scroll.value.toDp().value)
                        alpha = part
                        translationY = if (reduced) 0f else (1f - part) * 8.dp.toPx()
                    }
                    .clearAndSetSemantics {},
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 23.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).pageColumn().padding(bottom = 40.dp)) {
            Text(
                title,
                Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 18.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-.6).sp),
            )
            content()
        }
        if (foot != null) Column(Modifier.fillMaxWidth().pageColumn().padding(vertical = 12.dp), content = foot)
    }
}

/** What a [NoteCard] says. The colours tell about safety and never follow the accent. */
enum class NoteKind { GOOD, BAD, NEUTRAL }

/** A note on a coloured ground, before the cards it is about. */
@Composable
fun NoteCard(
    kind: NoteKind,
    @DrawableRes icon: Int,
    title: String?,
    text: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val mail = LocalMailColors.current
    val ground = when (kind) {
        NoteKind.GOOD -> mail.signalContainer
        NoteKind.BAD -> scheme.errorContainer
        NoteKind.NEUTRAL -> scheme.onSurface.copy(alpha = .05f)
    }
    val ink = when (kind) {
        NoteKind.GOOD -> lerp(scheme.onSurface, mail.signal, .78f)
        NoteKind.BAD -> scheme.onErrorContainer
        NoteKind.NEUTRAL -> scheme.onSurfaceVariant
    }
    Row(
        modifier.fillMaxWidth().background(ground, MaterialTheme.shapes.large).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = if (kind == NoteKind.GOOD) mail.signal else ink)
            Column(Modifier.weight(1f)) {
                val style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp)
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    if (title != null) Text(title, style = style, fontWeight = FontWeight.SemiBold)
                    Text(text, style = style)
                }
                if (action != null) Box(Modifier.padding(top = 12.dp)) { action() }
            }
        }
    }
}

/** The one thing to do on a page. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) =
    PageButton(text, onClick, modifier, icon, enabled, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) =
    PageButton(
        text, onClick, modifier, icon, enabled,
        MaterialTheme.colorScheme.onSurface.copy(alpha = .07f), MaterialTheme.colorScheme.onSurface,
    )

/** Deletes something. [solid]: the way out of a [NoteKind.BAD] note, on whose ground the pale one would not be seen. */
@Composable
fun DangerButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true,
    solid: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    PageButton(
        text, onClick, modifier, icon, enabled,
        if (solid) scheme.error else scheme.errorContainer, if (solid) scheme.onError else scheme.onErrorContainer,
    )
}

@Composable
private fun PageButton(
    text: String, onClick: () -> Unit, modifier: Modifier, @DrawableRes icon: Int?, enabled: Boolean, ground: Color, ink: Color,
) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val reduced = LocalReducedMotion.current
    val size by animateFloatAsState(
        if (pressed && !reduced) .97f else 1f, if (reduced) snap() else PrudiiMotion.fast(), label = "press",
    )
    Row(
        modifier.fillMaxWidth()
            .graphicsLayer {
                scaleX = size
                scaleY = size
            }
            .alpha(if (enabled) 1f else .42f)
            .clip(MaterialTheme.shapes.medium)
            .background(ground)
            .clickable(touch, ripple(color = ink), enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 50.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp), tint = ink)
        Text(text, Modifier.weight(1f, fill = false), color = ink, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** What is only there while it is [open]. */
@Composable
fun Unfold(open: Boolean, content: @Composable () -> Unit) {
    if (LocalReducedMotion.current) {
        AnimatedVisibility(open, enter = fadeIn(tween(FADE_MILLIS)), exit = fadeOut(tween(FADE_MILLIS))) { Column { content() } }
    } else {
        val fade = tween<Float>(130, easing = PrudiiMotion.Standard)
        AnimatedVisibility(
            open,
            enter = expandVertically(PrudiiMotion.room(IntSize(1, 1)), Alignment.Top) + fadeIn(fade),
            exit = shrinkVertically(PrudiiMotion.room(IntSize(1, 1)), Alignment.Top) + fadeOut(fade),
        ) { Column { content() } }
    }
}

/** The arrow of a row that opens an [Unfold]: turns over. Silent; the row says its state itself. */
@Composable
fun UnfoldCaret(open: Boolean) {
    val turn by animateFloatAsState(
        if (open) 180f else 0f, if (LocalReducedMotion.current) snap() else PrudiiMotion.room(), label = "caret",
    )
    Icon(
        painterResource(PrudiiIcons.CaretDown), null, Modifier.size(16.dp).graphicsLayer { rotationZ = turn },
        tint = MaterialTheme.colorScheme.outline,
    )
}
