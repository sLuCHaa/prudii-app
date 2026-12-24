package com.prudii.mail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import com.prudii.mail.ui.COMPOSE_BOUNDS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.LocalScreenVisibility
import com.prudii.mail.ui.LocalSharedTransition
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.ScreenBounds
import com.prudii.mail.ui.buttonGoes
import com.prudii.mail.ui.buttonReturns
import com.prudii.mail.ui.inert

/** Test tags of the ground of a screen: the one that is shown, and one on its way out. */
internal const val SCREEN = "screen"
internal const val LEAVING = "screen-leaving"

/**
 * One place of the app: what is shown and how deep in the stack it lies. Two values with the same [key] are the same place.
 * [fromButton]: the writing screen that the "compose" button opened.
 */
internal data class Place(val screen: Screen, val depth: Int, val key: String, val fromButton: Boolean = false)

private enum class Change { PAGE, OPEN, CLOSE, SENT }

private fun Transition.Segment<Place>.change(sentKey: String?): Change = change(initialState, targetState, sentKey)

private fun change(from: Place, to: Place, sentKey: String?): Change {
    val forward = to.depth >= from.depth
    return when {
        forward && to.screen is Screen.Compose -> Change.OPEN
        !forward && from.screen is Screen.Compose -> if (from.key == sentKey) Change.SENT else Change.CLOSE
        else -> Change.PAGE
    }
}

/**
 * Shows [place] and moves between places. [content] gets the place it is for, which on its way out is no longer [place]: it must
 * use only that. A place on its way out is a picture: no touch, no back, nothing read out. [sentKey] is the key of the writing
 * screen whose mail was sent; that one flies off.
 */
@Composable
internal fun ScreenChange(place: Place, sentKey: () -> String?, content: @Composable (Place) -> Unit) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val transition = updateTransition(place, label = "screens")
    SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val shared = this
        transition.AnimatedContent(
            transitionSpec = { if (reduced) crossFade() else screenChange(change(initialState, targetState, sentKey()), density, rtl) },
            contentKey = { it.key },
        ) { shown ->
            val leaving = transition.targetState.key != shown.key
            // Its back handlers go off below "started".
            val lifecycle = rememberLifecycleOwner(maxLifecycle = if (leaving) Lifecycle.State.CREATED else Lifecycle.State.RESUMED)
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycle,
                LocalSharedTransition provides shared.takeUnless { reduced },
                LocalScreenVisibility provides this.takeUnless { reduced },
            ) {
                Box(
                    Modifier.fillMaxSize().givesUpFocus(leaving).then(if (leaving) Modifier.inert(true, LEAVING) else Modifier.testTag(SCREEN)),
                ) {
                    if (shown.screen is Screen.Compose) {
                        // While it opens and closes the sheet has a motion of its own; the other changes move it as a whole.
                        val own = { transition.segment.change(sentKey()).let { it == Change.OPEN || it == Change.CLOSE } }
                        Sheet(shown.fromButton, own) { content(shown) }
                    } else {
                        content(shown)
                    }
                }
            }
        }
    }
}

private const val PAGE_MILLIS = 300
private const val SENT_MILLIS = 250
private const val FADE_MILLIS = 120
private val PageWay = 30.dp
private val SheetWay = 18.dp
private val SentWay = 110.dp
private const val BEHIND = .97f
private val Veil = Color.Black.copy(alpha = .12f)

private fun crossFade() = ContentTransform(fadeIn(tween(FADE_MILLIS)), fadeOut(tween(FADE_MILLIS)), sizeTransform = null)

@OptIn(ExperimentalAnimationApi::class) // the veil
private fun AnimatedContentTransitionScope<Place>.screenChange(change: Change, density: Density, rtl: Boolean): ContentTransform {
    fun px(way: Dp) = with(density) { way.roundToPx() }
    val rise = px(SheetWay)
    val (enter, exit) = when (change) {
        Change.PAGE -> {
            val way = px(PageWay) * (if (targetState.depth >= initialState.depth) 1 else -1) * (if (rtl) -1 else 1)
            val move = tween<IntOffset>(PAGE_MILLIS, easing = PrudiiMotion.Standard)
            val fade = tween<Float>(PAGE_MILLIS, easing = PrudiiMotion.Standard)
            slideInHorizontally(move) { way } + fadeIn(fade) to slideOutHorizontally(move) { -way } + fadeOut(fade)
        }
        Change.OPEN -> {
            val behind = scaleOut(PrudiiMotion.room(), targetScale = BEHIND) + veilOut(PrudiiMotion.room(), Veil)
            val sheet = if (targetState.fromButton) EnterTransition.None
            else slideInVertically(PrudiiMotion.room(IntOffset.VisibilityThreshold)) { rise } + fadeIn(PrudiiMotion.room())
            // The list stays behind the sheet until that covers it.
            sheet to behind + ExitTransition.KeepUntilTransitionsFinished
        }
        Change.CLOSE -> {
            val sheet = if (initialState.fromButton) ExitTransition.None
            else slideOutVertically(PrudiiMotion.fast(IntOffset.VisibilityThreshold)) { rise } + fadeOut(PrudiiMotion.fast())
            comesForward(PrudiiMotion.fast(), PrudiiMotion.fast()) to sheet
        }
        Change.SENT -> {
            val away = -px(SentWay)
            val sheet = slideOutVertically(sent()) { away } + scaleOut(sent(), targetScale = .94f) + fadeOut(sent())
            comesForward(PrudiiMotion.fast(), PrudiiMotion.fast()) to sheet
        }
    }
    // Deeper places lie above, on the way in and on the way out.
    return ContentTransform(enter, exit, targetContentZIndex = targetState.depth.toFloat(), sizeTransform = null)
}

@OptIn(ExperimentalAnimationApi::class)
private fun comesForward(size: FiniteAnimationSpec<Float>, light: FiniteAnimationSpec<Color>) =
    scaleIn(size, initialScale = BEHIND) + unveilIn(light, Veil)

private fun <T> sent() = tween<T>(SENT_MILLIS, easing = PrudiiMotion.Accelerate)

/** The keyboard of a place on its way out goes at once, unless the next place has taken the focus already. */
@Composable
private fun Modifier.givesUpFocus(leaving: Boolean): Modifier {
    val focus = LocalFocusManager.current
    var has by remember { mutableStateOf(false) }
    LaunchedEffect(leaving) { if (leaving && has) focus.clearFocus(force = true) }
    return onFocusChanged { has = it.hasFocus }
}

/** The ground of the writing screen. One [fromButton] grows out of the "compose" button and shrinks back into it. */
@Composable
private fun Sheet(fromButton: Boolean, own: () -> Boolean, content: @Composable () -> Unit) {
    val shared = LocalSharedTransition.current
    val screen = LocalScreenVisibility.current
    if (!fromButton || shared == null || screen == null) return Box(Modifier.fillMaxSize().testTag("compose-sheet")) { content() }
    GrowingSheet(shared, screen, own, content)
}

@Composable
private fun GrowingSheet(shared: SharedTransitionScope, screen: AnimatedVisibilityScope, own: () -> Boolean, content: @Composable () -> Unit) {
    val open by rememberUpdatedState(own)
    val ground = MaterialTheme.colorScheme.background
    val accent = MaterialTheme.colorScheme.primary
    // How far the sheet is open.
    val part = screen.transition.animateFloat(
        { if (!open()) snap() else if (targetState == EnterExitState.Visible) PrudiiMotion.room() else PrudiiMotion.fast() },
        label = "sheet",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    // Over the button it is solid; back there it goes at the end, when the button comes again.
    val solid = screen.transition.animateFloat(
        {
            if (!open()) snap() else if (targetState == EnterExitState.Visible) buttonGoes() else buttonReturns()
        },
        label = "sheet solid",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val colour = screen.transition.animateColor(
        { if (open() && targetState == EnterExitState.Visible) tween(140, easing = LinearEasing) else snap() },
        label = "sheet ground",
    ) { if (it == EnterExitState.PreEnter) accent else ground }
    with(shared) {
        val config = remember { OnlyWhile { open() } }
        val bounds = rememberSharedContentState(COMPOSE_BOUNDS, config)
        Box(
            Modifier.fillMaxSize()
                .sharedBounds(
                    bounds,
                    screen,
                    enter = EnterTransition.None,
                    exit = ExitTransition.None,
                    boundsTransform = ScreenBounds,
                    resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                    zIndexInOverlay = 1f,
                    clipInOverlayDuringTransition = remember(part) { GrowingCorners(part) },
                )
                .testTag("compose-sheet")
                // Without a button to be seen it only fades.
                .graphicsLayer { alpha = if (!open()) 1f else if (bounds.isMatchFound) solid.value else part.value.coerceIn(0f, 1f) }
                .drawBehind { drawRect(colour.value) },
        ) {
            Box(
                Modifier.skipToLookaheadSize().skipToLookaheadPosition().graphicsLayer {
                    if (!open()) return@graphicsLayer
                    alpha = ((part.value - .2f) / .8f).coerceIn(0f, 1f)
                    translationY = SheetWay.toPx() * (1f - part.value)
                },
            ) { content() }
        }
    }
}

/** The sheet and the button are one only while the sheet opens or closes, not when the mail flies off or another page comes. */
private class OnlyWhile(private val on: () -> Boolean) : SharedTransitionScope.SharedContentConfig {
    override val SharedTransitionScope.SharedContentState.isEnabled: Boolean get() = on()
}

/** From the round corners of the button to the edges of the screen. */
private class GrowingCorners(private val part: State<Float>) : SharedTransitionScope.OverlayClip {
    private val path = Path()

    override fun getClipPath(
        sharedContentState: SharedTransitionScope.SharedContentState,
        bounds: Rect,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Path {
        val round = with(density) { 20.dp.toPx() } * (1f - part.value).coerceIn(0f, 1f)
        path.rewind()
        path.addRoundRect(RoundRect(bounds, CornerRadius(round)))
        return path
    }
}
