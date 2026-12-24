package com.prudii.mail.inbox

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.ExperimentalTransitionApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.createChildTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import com.prudii.mail.ui.BackPeek
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalMailMotion
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.MailMotion
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.behindSize
import com.prudii.mail.ui.buttonGoes
import com.prudii.mail.ui.givesUpFocus
import com.prudii.mail.ui.inert
import com.prudii.mail.ui.stepsBack

/** Test tags of the mail above the list, and of the list while a mail covers it. */
internal const val MAIL_SURFACE = "mail-surface"
internal const val LIST_COVERED = "list-covered"

/** How far the mail is open when its ground is solid, when its content begins to come, and when the row is seen again. */
private const val SOLID = .3f
private const val CONTENT = .3f
private const val ROW = .65f
private const val CONTENT_GOES = 110

/** The mail comes ([from] = the part it starts at) until it is open. */
private fun ramp(part: Float, from: Float) = ((part - from) / (1f - from)).coerceIn(0f, 1f)

private class Side(override val transition: Transition<EnterExitState>) : AnimatedVisibilityScope

/** The ways between "closed" and "open", all of one change. */
private class Opening(
    val transition: Transition<Boolean>,
    /** From 0 (closed) to 1. */
    val part: State<Float>,
    val content: State<Float>,
    val row: State<Float>,
) {
    val running get() = transition.currentState != transition.targetState
}

@Composable
private fun rememberOpening(open: Boolean, reduced: Boolean): Opening {
    val transition = updateTransition(open, label = "mail")
    val part = transition.animateFloat(
        { if (reduced) tween(FADE_MILLIS) else if (targetState) PrudiiMotion.room() else PrudiiMotion.fast() }, label = "part",
    ) { if (it) 1f else 0f }
    val content = transition.animateFloat(
        { if (targetState) buttonGoes() else tween(CONTENT_GOES, easing = LinearEasing) }, label = "content",
    ) { if (it) 1f else 0f }
    val row = transition.animateFloat({ buttonGoes() }, label = "row") { if (it) 0f else 1f }
    return remember(transition) { Opening(transition, part, content, row) }
}

/**
 * The [list] and above it the [mail] with the id [open], which grows out of its row. While it is covered the list stays as it is,
 * but nobody sees, hears or touches it. With [beside] the mail has a place of its own next to the list: then [list] is all there is.
 */
@OptIn(ExperimentalTransitionApi::class)
@Composable
internal fun MailOverList(open: Long?, beside: Boolean, peek: BackPeek, list: @Composable () -> Unit, mail: @Composable () -> Unit) {
    val reduced = LocalReducedMotion.current
    // A closed mail is still seen while it goes away.
    var last by remember { mutableStateOf(open) }
    if (open != null && open != last) last = open
    val covered = !beside && open != null
    // From one pane to two and back nothing opens or closes.
    val opening = key(beside) { rememberOpening(covered, reduced) }
    with(peek) {
        SharedTransitionLayout(Modifier.fillMaxSize().follows()) {
            val motion: @Composable (Transition<EnterExitState>, (Boolean) -> Boolean) -> MailMotion? = { side, meets ->
                val shared = this
                remember(shared, side, opening) {
                    MailMotion(
                        shared, Side(side), { last }, { opening.running }, meets, { opening.transition.targetState },
                        row = { opening.row.value * ramp(1f - opening.part.value, 1f - ROW) },
                    )
                }.takeUnless { reduced }
            }
            Box(
                Modifier.fillMaxSize()
                    .drawWithContent { if (!covered || opening.running || peek.part != 0f) drawContent() }
                    .stays()
                    .stepsBack { if (reduced || (!covered && !opening.running)) null else opening.part.value }
                    .inert(covered, LIST_COVERED)
                    .givesUpFocus(covered)
                    .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
                    .focusGroup(),
            ) {
                val side = opening.transition.createChildTransition("list") {
                    if (!it) EnterExitState.Visible else if (covered) EnterExitState.PostExit else EnterExitState.PreEnter
                }
                val motionOfList = motion(side) { placed ->
                    // At rest behind the mail Compose would keep the two together, and not follow a row that changes its place meanwhile.
                    // A list also builds rows that are not on the screen yet: nothing can start from there.
                    if (opening.running) placed else !opening.transition.currentState
                }
                CompositionLocalProvider(LocalMailMotion provides if (beside) null else motionOfList) { list() }
            }
            val shown = last
            if (shown != null && (covered || opening.running)) {
                val side = opening.transition.createChildTransition("mail") {
                    if (it) EnterExitState.Visible else if (covered) EnterExitState.PreEnter else EnterExitState.PostExit
                }
                Above(shown, opening, !covered, peek, motion(side) { true }, mail)
            }
        }
    }
}

@Composable
private fun Above(id: Long, opening: Opening, leaving: Boolean, peek: BackPeek, motion: MailMotion?, mail: @Composable () -> Unit) {
    val ground = motion?.ground(id, zIndex = 0f)
    val found = { ground != null && ground.found() }
    val shapes = MaterialTheme.shapes
    // Its back handlers go off below "started".
    val lifecycle = rememberLifecycleOwner(maxLifecycle = if (leaving) Lifecycle.State.CREATED else Lifecycle.State.RESUMED)
    CompositionLocalProvider(LocalLifecycleOwner provides lifecycle, LocalMailMotion provides motion) {
        Box(
            Modifier.fillMaxSize().then(ground?.modifier ?: Modifier)
                .givesUpFocus(leaving)
                .then(if (leaving) Modifier.inert(true, MAIL_SURFACE) else Modifier.testTag(MAIL_SURFACE))
                .graphicsLayer {
                    val part = opening.part.value
                    val away = (1f - part).coerceIn(0f, 1f)
                    alpha = (if (found()) part / SOLID else part).coerceIn(0f, 1f)
                    if (ground != null && !found()) {
                        scaleX = behindSize(away)
                        scaleY = scaleX
                    }
                    // From the ground of the row to the edges of the screen; what follows the finger is round too.
                    val row = if (found()) away else 0f
                    val round = shapes.medium.topStart.toPx(size, this) * row + shapes.large.topStart.toPx(size, this) * peek.part.coerceAtLeast(0f)
                    clip = round > 0f
                    if (clip) shape = Cut(RowSide.toPx() * row, RowGap.toPx() * row, round)
                }
                .background(MaterialTheme.colorScheme.background),
        ) {
            Box(
                (ground?.inside ?: Modifier).graphicsLayer {
                    alpha = if (found()) opening.content.value * ramp(opening.part.value, CONTENT) else 1f
                },
            ) { mail() }
        }
    }
}

/** A round rectangle, [side] and [gap] pixels inside of the edges. */
private data class Cut(val side: Float, val gap: Float, val round: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(Rect(side, gap, size.width - side, size.height - gap), CornerRadius(round)))
}
