package com.prudii.mail.inbox

import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.prudii.mail.ui.COMPOSE_BOUNDS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.LocalScreenVisibility
import com.prudii.mail.ui.LocalSharedTransition
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.ScreenBounds
import com.prudii.mail.ui.buttonGoes
import com.prudii.mail.ui.buttonReturns
import com.prudii.mail.ui.isDark

/**
 * Starts a new mail: icon and word, or the icon alone as a square. [labelled] is a lambda, so that a change only
 * reaches this button and not the whole screen around it.
 */
@Composable
internal fun ComposeButton(labelled: () -> Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val word = stringResource(R.string.compose_new)
    val scheme = MaterialTheme.colorScheme
    val target = if (labelled()) 1f else 0f
    val reduced by rememberUpdatedState(LocalReducedMotion.current)
    val goal by rememberUpdatedState(target)
    val animated = animateFloatAsState(target, PrudiiMotion.fast(), label = "compose button")
    // The spring swings a little too far; the button must not become smaller than its icon.
    val open = { if (reduced) goal else animated.value.coerceIn(0f, 1f) }
    val withWord by remember { derivedStateOf { goal > 0f || open() > 0f } }
    val shape = MaterialTheme.shapes.large
    Layout(
        content = {
            Icon(painterResource(PrudiiIcons.Compose), null, tint = scheme.onPrimary)
            if (withWord) {
                Text(
                    word,
                    // The button itself says the word, in both forms.
                    Modifier.graphicsLayer { alpha = open() }.clearAndSetSemantics { testTag = "compose-label" },
                    color = scheme.onPrimary,
                    fontWeight = FontWeight.SemiBold,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
        modifier = modifier
            .growsIntoSheet()
            .composeShadow(scheme)
            .clip(shape)
            .background(accentGround(scheme))
            .clickable(interactionSource = null, indication = ripple(color = scheme.onPrimary), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = word },
    ) { parts, limits ->
        val square = 56.dp.roundToPx()
        val side = 16.dp.roundToPx()
        val iconSize = 24.dp.roundToPx()
        val icon = parts[0].measure(Constraints.fixed(iconSize, iconSize))
        val textStart = side + iconSize + 10.dp.roundToPx()
        val room = if (limits.hasBoundedWidth) (limits.maxWidth - textStart - side).coerceAtLeast(0) else Constraints.Infinity
        val text = parts.getOrNull(1)?.measure(Constraints(maxWidth = room))
        val full = if (text == null) square else maxOf(square, textStart + text.width + side)
        // Large text may need a higher button.
        val high = if (text == null) square else maxOf(square, text.height + 16.dp.roundToPx())
        val width = limits.constrainWidth(lerp(square, full, open()))
        val height = limits.constrainHeight(lerp(square, high, open()))
        layout(width, height) {
            icon.placeRelative(side, (height - iconSize) / 2)
            text?.placeRelative(textStart, (height - text.height) / 2)
        }
    }
}

/** The writing screen grows out of the button and shrinks back into it. The button fades away under it, and in at the end. */
@Composable
private fun Modifier.growsIntoSheet(): Modifier {
    val shared = LocalSharedTransition.current ?: return this
    val screen = LocalScreenVisibility.current ?: return this
    return with(shared) {
        sharedBounds(
            rememberSharedContentState(COMPOSE_BOUNDS),
            screen,
            enter = fadeIn(buttonReturns()),
            exit = fadeOut(buttonGoes()),
            boundsTransform = ScreenBounds,
            // The button keeps its size in the middle: a new size in each frame would draw its shadow anew.
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.None, Alignment.Center),
        )
    }
}

private fun accentGround(scheme: ColorScheme) = Brush.verticalGradient(
    0f to lerp(scheme.primary, Color.White, .12f),
    .45f to scheme.primary,
    1f to lerp(scheme.primary, Color.Black, .12f),
)

@Composable
private fun Modifier.composeShadow(scheme: ColorScheme): Modifier {
    val shape = MaterialTheme.shapes.large
    val dark = scheme.isDark
    val glow = Shadow(
        radius = 22.dp,
        spread = (-8).dp,
        offset = DpOffset(0.dp, 10.dp),
        color = if (dark) Color.Black.copy(alpha = .8f) else scheme.primary.copy(alpha = .6f),
    )
    if (dark) return dropShadow(shape, glow)
    return dropShadow(shape, glow).dropShadow(shape, Shadow(radius = 2.dp, offset = DpOffset(0.dp, 1.dp), color = Color.Black.copy(alpha = .35f)))
}
