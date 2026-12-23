package com.prudii.mail.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Mail colours that Material's scheme has no role for. */
data class MailColors(
    val star: Color,
    val signal: Color,
    val signalContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val textFaint: Color,
    /** Ground of a menu that lies over the list. */
    val menu: Color,
)

internal val LightScheme = lightColorScheme(
    primary = Color(0xFFB4522E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF6E6E0),
    onPrimaryContainer = Color(0xFF632D19),
    secondary = Color(0xFF52525B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6E6E0),
    onSecondaryContainer = Color(0xFF632D19),
    tertiary = Color(0xFF854D0E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFCF1D8),
    onTertiaryContainer = Color(0xFF854D0E),
    error = Color(0xFFB42323),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCEBEB),
    onErrorContainer = Color(0xFFB42323),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF18181B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF18181B),
    surfaceVariant = Color(0xFFF4F4F5),
    onSurfaceVariant = Color(0xFF52525B),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F4F5),
    surfaceContainer = Color(0xFFF4F4F5),
    surfaceContainerHigh = Color(0xFFF4F4F5),
    surfaceContainerHighest = Color(0xFFF4F4F5),
    inverseSurface = Color(0xFF18181B),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFFE0764C),
    outline = Color(0xFF62626A),
    outlineVariant = Color(0xFFE4E4E7),
)

internal val DarkScheme = darkColorScheme(
    primary = Color(0xFFE0764C),
    onPrimary = Color(0xFF18181B),
    primaryContainer = Color(0xFF3A2620),
    onPrimaryContainer = Color(0xFFEBA68B),
    secondary = Color(0xFFA1A1AA),
    onSecondary = Color(0xFF18181B),
    secondaryContainer = Color(0xFF3A2620),
    onSecondaryContainer = Color(0xFFEBA68B),
    tertiary = Color(0xFFFACC15),
    onTertiary = Color(0xFF18181B),
    tertiaryContainer = Color(0xFF30290F),
    onTertiaryContainer = Color(0xFFFACC15),
    error = Color(0xFFF87171),
    onError = Color(0xFF18181B),
    errorContainer = Color(0xFF371E20),
    onErrorContainer = Color(0xFFF87171),
    background = Color(0xFF121214),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF121214),
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF1D1D20),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLowest = Color(0xFF121214),
    surfaceContainerLow = Color(0xFF1D1D20),
    surfaceContainer = Color(0xFF1D1D20),
    surfaceContainerHigh = Color(0xFF1D1D20),
    surfaceContainerHighest = Color(0xFF1D1D20),
    inverseSurface = Color(0xFFF4F4F5),
    inverseOnSurface = Color(0xFF121214),
    inversePrimary = Color(0xFFB4522E),
    outline = Color(0xFF9A9AA3),
    outlineVariant = Color(0xFF303034),
)

internal val LightMail = MailColors(
    star = Color(0xFFB45309),
    signal = Color(0xFF19795A),
    signalContainer = Color(0xFFE3EFEB),
    warning = Color(0xFF854D0E),
    warningContainer = Color(0xFFFCF1D8),
    textFaint = Color(0xFF62626A),
    menu = Color(0xFFFFFFFF),
)

internal val DarkMail = MailColors(
    star = Color(0xFFFBBF24),
    signal = Color(0xFF3DDC97),
    signalContainer = Color(0xFF17302A),
    warning = Color(0xFFFACC15),
    warningContainer = Color(0xFF30290F),
    textFaint = Color(0xFF9A9AA3),
    menu = Color(0xFF29292D),
)

/** Set by [PrudiiTheme]. */
val LocalMailColors = staticCompositionLocalOf { LightMail }
