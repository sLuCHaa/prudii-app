package com.prudii.mail.settings

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion

/** A large value with a small line below it: the used storage, the version. */
@Composable
internal fun BigValue(value: String, caption: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-.6).sp),
            fontWeight = FontWeight.Bold,
        )
        Text(caption, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A bar that fills as far as [share] (0 to 1) says, with the spring of the page; without [share] a piece runs along it. With
 * less motion the first one jumps and the second one stands still.
 */
@Composable
internal fun ProgressLine(share: Float?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val shown by animateFloatAsState(share?.coerceIn(0f, 1f) ?: 0f, if (reduced) snap() else PrudiiMotion.room(.001f), label = "progress")
    val run = rememberInfiniteTransition(label = "unknown")
    val along by run.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "run")
    Canvas(
        modifier.fillMaxWidth().height(8.dp).semantics {
            progressBarRangeInfo = if (share == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(shown, 0f..1f)
        },
    ) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(scheme.onSurface.copy(alpha = .08f), cornerRadius = round)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val (start, end) = when {
            share != null -> 0f to shown
            reduced -> .3f to .6f
            else -> (along * 1.4f - .4f).coerceAtLeast(0f) to (along * 1.4f).coerceAtMost(1f)
        }
        if (end > start) {
            val left = size.width * start
            val width = size.width * (end - start)
            drawRoundRect(scheme.primary, Offset(if (rtl) size.width - left - width else left, 0f), Size(width, size.height), round)
        }
    }
}
