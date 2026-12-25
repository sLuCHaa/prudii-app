package com.prudii.mail.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Test tag of the sender in an open mail. */
const val MAIL_SENDER = "mail-sender"

/**
 * One side of the change between a row of the list and its mail; [visibility] is the coming and going of that side. The parts of
 * the two sides find each other by the id of the mail.
 */
class MailMotion(
    private val shared: SharedTransitionScope,
    private val visibility: AnimatedVisibilityScope,
    /** The mail that opens or closes. */
    private val mail: () -> Long?,
    private val running: () -> Boolean,
    /**
     * Whether a part of this side can turn into its other half, which depends on whether it has had a place yet. At rest it has to
     * be able to all the time: Compose remembers only then where to start from.
     */
    private val meets: (placed: Boolean) -> Boolean,
    private val opening: () -> Boolean,
    /** How much is seen of the row that turns into the mail. */
    private val row: () -> Float,
) {
    // By the way, not by the size: all parts have to move alike, also those that get smaller while the mail opens.
    private val way = BoundsTransform { _, _ ->
        if (opening()) PrudiiMotion.room(Rect.VisibilityThreshold) else PrudiiMotion.fast(Rect.VisibilityThreshold)
    }

    internal val moves: Boolean get() = running()

    /** The same, but its parts turn into nothing while they are [off]. */
    fun unless(off: () -> Boolean) = MailMotion(shared, visibility, mail, running, { placed -> !off() && meets(placed) }, opening, row)

    @Composable
    private fun rememberPart(name: String, id: Long): Part = remember(this, name, id) { Part(meets) }

    /** The row or the mail as a whole. [inside] keeps the content as it is at rest; [found]: whether the other side is there. */
    class Ground(val modifier: Modifier, val inside: Modifier, val found: () -> Boolean)

    @Composable
    fun ground(id: Long, zIndex: Float): Ground = with(shared) {
        val part = rememberPart("row", id)
        val state = rememberSharedContentState("mail-row-$id", part)
        Ground(
            part.modifier.sharedBounds(
                state,
                visibility,
                enter = EnterTransition.None,
                exit = ExitTransition.None,
                boundsTransform = way,
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                zIndexInOverlay = zIndex,
            ),
            Modifier.skipToLookaheadSize().skipToLookaheadPosition(),
        ) { state.isMatchFound }
    }

    @Composable
    internal fun Row(id: Long, content: @Composable () -> Unit) {
        val ground = ground(id, zIndex = 1f)
        Box(ground.modifier) {
            Box(ground.inside.graphicsLayer { alpha = if (mail() == id) row() else 1f }) { content() }
        }
    }

    @Composable
    internal fun picture(id: Long): Modifier = with(shared) {
        val part = rememberPart("picture", id)
        part.modifier.sharedElement(
            rememberSharedContentState("mail-picture-$id", part), visibility, boundsTransform = way, zIndexInOverlay = 2f,
        )
    }

    /** The two names have different letters, so one fades into the other. */
    @Composable
    internal fun sender(id: Long): Modifier = with(shared) {
        val part = rememberPart("sender", id)
        part.modifier.sharedBounds(
            rememberSharedContentState("mail-sender-$id", part),
            visibility,
            enter = fadeIn(buttonGoes()),
            exit = fadeOut(buttonGoes()),
            boundsTransform = way,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillHeight, Alignment.CenterStart),
            zIndexInOverlay = 2f,
        )
    }

    private class Part(private val meets: (placed: Boolean) -> Boolean) : SharedTransitionScope.SharedContentConfig {
        private var placed by mutableStateOf(false)
        val modifier = Modifier.onPlaced { placed = true }

        override val SharedTransitionScope.SharedContentState.isEnabled: Boolean get() = meets(placed)

        /** A row that leaves the list while the mail goes back to it: the mail ends where the row was. */
        override fun SharedTransitionScope.SharedContentState.alternativeTargetBoundsInTransitionScopeAfterRemoval(
            targetBoundsBeforeRemoval: Rect,
            sharedTransitionLayoutSize: Size,
        ): Rect = targetBoundsBeforeRemoval
    }
}

/** The side a part belongs to. Null: nothing turns into anything (list and mail side by side, previews, reduced motion). */
val LocalMailMotion: ProvidableCompositionLocal<MailMotion?> = staticCompositionLocalOf { null }

/** Around a row of the list, outside of what can be swiped: it turns into the mail [id]. */
@Composable
fun MailRowMotion(id: Long, content: @Composable () -> Unit) {
    val motion = LocalMailMotion.current ?: return content()
    motion.Row(id, content)
}

/** The picture of the sender of the mail [id], in the row and in the mail. */
@Composable
fun Modifier.mailPicture(id: Long): Modifier = then(LocalMailMotion.current?.picture(id) ?: Modifier)

/** The name of the sender of the mail [id], in the row and in the mail. It has to be as wide as its text. */
@Composable
fun Modifier.mailSender(id: Long): Modifier = then(LocalMailMotion.current?.sender(id) ?: Modifier).testTag(MAIL_SENDER)

private const val PAGE_MILLIS = 110
private const val PAGE_LIMIT_MILLIS = 800L

/** Not 0: a WebView that is not drawn at all might never say that it is ready. */
private const val HARDLY_SEEN = .01f
private val PageRise = 6.dp

/**
 * For what is too heavy to be moved (the page of a mail): it comes when the mail has arrived at its place and the page is [ready],
 * also where nothing moves. After 800 ms it comes in any case.
 */
@Composable
fun Modifier.afterMailMotion(ready: Boolean): Modifier {
    val motion by rememberUpdatedState(LocalMailMotion.current)
    val readyNow by rememberUpdatedState(ready)
    val reduced = LocalReducedMotion.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withTimeoutOrNull(PAGE_LIMIT_MILLIS) { snapshotFlow { readyNow && motion?.moves != true }.first { it } }
        shown = true
    }
    val seen = animateFloatAsState(
        if (shown) 1f else 0f, tween(if (reduced) FADE_MILLIS else PAGE_MILLIS, easing = PrudiiMotion.Out), label = "page",
    )
    return graphicsLayer {
        alpha = HARDLY_SEEN + (1f - HARDLY_SEEN) * seen.value
        translationY = if (reduced) 0f else PageRise.toPx() * (1f - seen.value)
    }
}
