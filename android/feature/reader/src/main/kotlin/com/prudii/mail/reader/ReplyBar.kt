package com.prudii.mail.reader

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import kotlin.math.abs

/** From this width on the page has room to spare: the reply button keeps its size and the bar stays. */
internal val WideReader = 600.dp

/** A wide but low window (a phone on its side) has no room for a bar that stays. */
internal val HighReader = 480.dp

/** The mail and what belongs to it: at most 720 dp and the edge on both sides. */
internal val ReaderEdge = 20.dp
internal val ReaderWidth = 720.dp + ReaderEdge * 2

/**
 * Whether the reply bar is out of the way: it goes when the mail is read on and comes when it is scrolled back, and at both ends.
 * All in pixels: [step] is what counts as a movement, [top] and [bottom] how near an end counts as there.
 */
internal class ReplyBarPlace(private val step: Float, private val top: Float, private val bottom: Float) {
    var away by mutableStateOf(false)
        private set
    private var last = 0

    fun scrolled(y: Int, max: Int) {
        if (y < top || max - y < bottom) {
            away = false
            last = y
        } else if (abs(y - last) > step) {
            away = y > last
            last = y
        }
    }

    fun show() {
        away = false
    }
}

/** True while TalkBack (or another reader by touch) is on. */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager }
    var on by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        on = manager.isTouchExplorationEnabled // it may have changed before the listener was there
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** What is pressed gives way a little. */
@Composable
internal fun Modifier.pressed(source: InteractionSource): Modifier {
    if (LocalReducedMotion.current) return this
    val down by source.collectIsPressedAsState()
    val size = animateFloatAsState(if (down) .97f else 1f, tween(120, easing = PrudiiMotion.Standard), label = "pressed")
    return graphicsLayer {
        scaleX = size.value
        scaleY = size.value
    }
}

/** Over the end of the mail: reply, reply all (only with more than one other person), forward. */
@Composable
internal fun ReplyBar(replyAll: Boolean, away: Boolean, actions: ReaderActions, onFocus: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val gone = animateFloatAsState(if (away) 1f else 0f, if (reduced) tween(FADE_MILLIS) else PrudiiMotion.fast(), label = "replyBar")
    BoxWithConstraints(
        modifier.fillMaxWidth()
            .onFocusChanged { if (it.hasFocus) onFocus() }
            .graphicsLayer {
                if (reduced) {
                    alpha = 1f - gone.value
                    // Not seen any more: out of reach as well.
                    translationY = if (gone.value >= 1f) size.height else 0f
                } else {
                    translationY = size.height * gone.value.coerceAtLeast(0f)
                }
            }
            .background(Brush.verticalGradient(0f to scheme.background.copy(alpha = 0f), .22f to scheme.background))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .testTag("replyBar"),
        contentAlignment = Alignment.TopCenter,
    ) {
        val wide = maxWidth >= WideReader
        Row(
            Modifier.widthIn(max = ReaderWidth).fillMaxWidth()
                .padding(start = if (wide) ReaderEdge else 16.dp, end = if (wide) ReaderEdge else 16.dp, top = 14.dp, bottom = 10.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            val filled = ButtonDefaults.buttonColors()
            val quiet = ButtonDefaults.buttonColors(lerp(scheme.surfaceContainerLow, scheme.onSurface, .12f), scheme.onSurface)
            BarButton(PrudiiIcons.Reply, R.string.reader_reply, "reply", filled, if (wide) Modifier.width(220.dp) else Modifier.weight(1f), true, actions.onReply)
            if (replyAll) BarButton(PrudiiIcons.ReplyAll, R.string.reader_reply_all, "replyAll", quiet, Modifier.width(60.dp), false, actions.onReplyAll)
            BarButton(PrudiiIcons.Forward, R.string.reader_forward, "forward", quiet, Modifier.width(60.dp), false, actions.onForward)
        }
    }
}

@Composable
private fun BarButton(icon: Int, label: Int, tag: String, colors: ButtonColors, modifier: Modifier, words: Boolean, onClick: () -> Unit) {
    val text = stringResource(label)
    val source = remember { MutableInteractionSource() }
    Button(
        onClick,
        modifier.pressed(source).heightIn(min = 52.dp).testTag(tag).then(if (words) Modifier else Modifier.semantics { contentDescription = text }),
        shape = RoundedCornerShape(18.dp),
        colors = colors,
        contentPadding = PaddingValues(horizontal = if (words) 12.dp else 0.dp),
        interactionSource = source,
    ) {
        Icon(painterResource(icon), null)
        if (words) Text(text, Modifier.padding(start = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
