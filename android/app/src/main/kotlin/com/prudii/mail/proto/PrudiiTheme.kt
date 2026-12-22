package com.prudii.mail.proto

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFFB4522E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF6E6E0),
    onPrimaryContainer = Color(0xFF632D19),
    secondaryContainer = Color(0xFFF6E6E0),
    onSecondaryContainer = Color(0xFF632D19),
    tertiaryContainer = Color(0xFFFCF1D8),
    onTertiaryContainer = Color(0xFF854D0E),
    error = Color(0xFFB42323),
    onError = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF18181B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF18181B),
    onSurfaceVariant = Color(0xFF52525B),
    surfaceContainer = Color(0xFFF4F4F5),
    surfaceContainerHigh = Color(0xFFF4F4F5),
    surfaceContainerHighest = Color(0xFFF4F4F5),
    outline = Color(0xFF62626A),
    outlineVariant = Color(0xFFE4E4E7),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFE0764C),
    onPrimary = Color(0xFF18181B),
    primaryContainer = Color(0xFF3A2620),
    onPrimaryContainer = Color(0xFFEBA68B),
    secondaryContainer = Color(0xFF3A2620),
    onSecondaryContainer = Color(0xFFEBA68B),
    tertiaryContainer = Color(0xFF30290F),
    onTertiaryContainer = Color(0xFFFACC15),
    error = Color(0xFFF87171),
    onError = Color(0xFF18181B),
    background = Color(0xFF121214),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF121214),
    onSurface = Color(0xFFF4F4F5),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainer = Color(0xFF1D1D20),
    surfaceContainerHigh = Color(0xFF1D1D20),
    surfaceContainerHighest = Color(0xFF1D1D20),
    outline = Color(0xFF9A9AA3),
    outlineVariant = Color(0xFF303034),
)

@Composable
fun PrudiiTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light, content = content)
