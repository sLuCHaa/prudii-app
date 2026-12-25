package com.prudii.mail.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag

/** Where parts of two screens can turn into one another. Null: nothing may (previews, tests of one screen, reduced motion). */
val LocalSharedTransition: ProvidableCompositionLocal<SharedTransitionScope?> = staticCompositionLocalOf { null }

/** The coming and going of the screen a part belongs to. Null together with [LocalSharedTransition]. */
val LocalScreenVisibility: ProvidableCompositionLocal<AnimatedVisibilityScope?> = staticCompositionLocalOf { null }

/** Key of the bounds that the "compose" button and the writing screen share. */
const val COMPOSE_BOUNDS = "compose-bounds"

/** How shared bounds move: growing into a screen like a large surface, shrinking back faster. */
val ScreenBounds = BoundsTransform { from, to ->
    if (to.width * to.height >= from.width * from.height) PrudiiMotion.room(Rect.VisibilityThreshold)
    else PrudiiMotion.fast(Rect.VisibilityThreshold)
}

/** The button and the sheet change places under these fades, on the way out and on the way back. */
fun <T> buttonGoes() = tween<T>(90, easing = LinearEasing)
fun <T> buttonReturns() = tween<T>(116, delayMillis = 110, easing = LinearEasing)

/** How long a cross-fade takes where nothing may move. */
const val FADE_MILLIS = 120

private const val BEHIND = .97f
private const val VEIL = .12f

/**
 * Steps back behind what opens above: it gets smaller, and darker up to the edges of the place, which the smaller content no
 * longer reaches. [away] goes from 0 (in front) to 1; null: it has nothing to do with the change.
 */
fun Modifier.stepsBack(away: () -> Float?): Modifier = this
    .drawWithContent {
        drawContent()
        away()?.let { drawRect(Color.Black, alpha = (VEIL * it).coerceIn(0f, 1f)) }
    }
    .graphicsLayer {
        val part = away()
        val size = behindSize(part ?: 0f)
        scaleX = size
        scaleY = size
        // The menu waits just outside the left edge and would look in there.
        clip = part != null
    }

/** The size of something that lies [away] behind its place, or comes from there. */
fun behindSize(away: Float): Float = 1f - (1f - BEHIND) * away

/** The keyboard of a place on its way out goes at once, unless the next place has taken the focus already. */
@Composable
fun Modifier.givesUpFocus(leaving: Boolean): Modifier {
    val focus = LocalFocusManager.current
    var has by remember { mutableStateOf(false) }
    LaunchedEffect(leaving) { if (leaving && has) focus.clearFocus(force = true) }
    return onFocusChanged { has = it.hasFocus }
}

/** While [on], what is inside is only a picture: it takes no touch and is not read out. [tag] is for tests. */
fun Modifier.inert(on: Boolean, tag: String): Modifier = if (!on) this else this
    .clearAndSetSemantics { testTag = tag }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
