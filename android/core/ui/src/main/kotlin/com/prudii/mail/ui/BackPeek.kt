package com.prudii.mail.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val SMALLER = .1f
private val Aside = 22.dp

/** How far a screen follows the finger of the back gesture: it gets smaller and makes way to the side. */
class BackPeek internal constructor(private val scope: CoroutineScope) {
    private val way = Animatable(0f)
    private var side by mutableFloatStateOf(0f)

    /** 0: at its place, 1: as far as it follows. */
    val part: Float get() = way.value

    /** [progress] of the gesture from 0 to 1. [side]: 1 to the right, -1 to the left, 0 stays in the middle. */
    suspend fun follow(progress: Float, side: Float) {
        this.side = side
        way.snapTo(progress)
    }

    /** The finger is gone: back to its place, from wherever it is. */
    fun release() {
        scope.launch {
            // What closes instead starts a frame later; without waiting for it the screen would grow first.
            withFrameNanos {}
            way.animateTo(0f, PrudiiMotion.fast())
        }
    }

    /** What is inside follows the finger. */
    fun Modifier.follows(): Modifier = graphicsLayer {
        scaleX = 1f - SMALLER * way.value
        scaleY = scaleX
        translationX = side * Aside.toPx() * way.value
    }

    /** Inside of what [follows], this keeps its place. */
    fun Modifier.stays(): Modifier = graphicsLayer {
        scaleX = 1f / (1f - SMALLER * way.value)
        scaleY = scaleX
        translationX = -side * Aside.toPx() * way.value * scaleX
    }
}

@Composable
fun rememberBackPeek(): BackPeek {
    val scope = rememberCoroutineScope()
    return remember(scope) { BackPeek(scope) }
}
