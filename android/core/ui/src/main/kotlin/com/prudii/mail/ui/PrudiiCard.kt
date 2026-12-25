package com.prudii.mail.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val ShadowColor = Color(0xFF18181B)

/** The ground of a [PrudiiCard]. */
internal val ColorScheme.card: Color get() = if (isDark) surfaceContainerLow else surfaceContainerLowest

/**
 * The ground for one thing among others: a shadow in light, a line in dark, where a shadow would not be seen. The shadow is
 * the platform's own and not dropShadow, which makes a bitmap as large as the card: too large for the text of a long mail.
 */
@Composable
fun PrudiiCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val dark = scheme.isDark
    Surface(
        if (dark) modifier else modifier.shadow(6.dp, shape, clip = false, ambientColor = ShadowColor, spotColor = ShadowColor),
        shape = shape,
        color = scheme.card,
        contentColor = scheme.onSurface,
        border = if (dark) BorderStroke(1.dp, scheme.outlineVariant) else null,
    ) { Column(content = content) }
}
