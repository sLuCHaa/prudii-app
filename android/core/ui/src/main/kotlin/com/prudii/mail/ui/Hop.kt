package com.prudii.mail.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** The size a star starts from when it is set. */
private const val SMALL = .5f

/**
 * Hops when [on] turns true while it is seen: not when it comes into view, and not when [of], the thing it belongs to, is
 * another one.
 */
@Composable
fun Modifier.hopsWhenSet(on: Boolean, of: Any? = null): Modifier {
    if (LocalReducedMotion.current) return this
    val before = remember(of) { booleanArrayOf(on) }
    // Made together with the new state, or it would be seen at full size for one frame.
    val size = remember(of, on) { Animatable(if (on && !before[0]) SMALL else 1f) }
    SideEffect { before[0] = on }
    LaunchedEffect(size) { if (size.value != 1f) size.animateTo(1f, PrudiiMotion.bounce()) }
    return graphicsLayer {
        scaleX = size.value
        scaleY = size.value
    }
}
