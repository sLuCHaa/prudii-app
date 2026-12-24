package com.prudii.mail.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

private val ShadowColor = Color(0xFF18181B)

@Composable
fun PrudiiCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    // The app can be dark while the system is not, so the colours decide. A shadow would not be seen on a dark ground.
    val dark = scheme.background.luminance() < .5f
    Surface(
        if (dark) modifier else modifier.cardShadow(shape),
        shape = shape,
        color = if (dark) scheme.surfaceContainerLow else scheme.surfaceContainerLowest,
        contentColor = scheme.onSurface,
        border = if (dark) BorderStroke(1.dp, scheme.outlineVariant) else null,
    ) { Column(content = content) }
}

private fun Modifier.cardShadow(shape: Shape) =
    dropShadow(shape, Shadow(radius = 32.dp, spread = (-18).dp, offset = DpOffset(0.dp, 14.dp), color = ShadowColor.copy(alpha = .4f)))
        .dropShadow(shape, Shadow(radius = 2.dp, offset = DpOffset(0.dp, 1.dp), color = ShadowColor.copy(alpha = .06f)))
