package com.prudii.mail.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

/** While [on], what is inside is only a picture: it takes no touch and is not read out. [tag] is for tests. */
fun Modifier.inert(on: Boolean, tag: String): Modifier = if (!on) this else this
    .clearAndSetSemantics { testTag = tag }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
