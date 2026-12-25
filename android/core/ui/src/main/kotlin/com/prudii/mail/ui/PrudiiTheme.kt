package com.prudii.mail.ui

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The one place to swap the font. The desktop's fonts may not be redistributed in this repository.
private val AppFont: FontFamily = FontFamily.Default

private fun style(size: Float, line: Float, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = AppFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

// Sizes and weights from the mockups; unread rows make their weight heavier at the place of use.
private val AppTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = AppFont),
        displayMedium = displayMedium.copy(fontFamily = AppFont),
        displaySmall = displaySmall.copy(fontFamily = AppFont),
        headlineLarge = headlineLarge.copy(fontFamily = AppFont),
        headlineMedium = headlineMedium.copy(fontFamily = AppFont),
        headlineSmall = style(24f, 29f, FontWeight.Bold), // subject of an open mail
        titleLarge = style(21f, 26f, FontWeight.Bold), // screen title
        titleMedium = style(15.5f, 22f, FontWeight.SemiBold), // sender of an open mail
        titleSmall = style(15f, 21f, FontWeight.Medium), // sender in the list
        bodyLarge = style(16f, 25f), // mail text
        bodyMedium = style(14.5f, 20f), // subject in the list
        bodySmall = style(13.5f, 19f), // preview, banner, details
        labelLarge = style(14.5f, 20f, FontWeight.SemiBold), // buttons
        labelMedium = style(13.5f, 18f, FontWeight.Medium), // chips, snackbar
        labelSmall = style(12.5f, 17f), // time, group headings
    )
}

// Rounder than Material's own set; extraSmall stays.
private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@RequiresApi(Build.VERSION_CODES.S)
private fun wallpaperScheme(context: Context, dark: Boolean) =
    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

/** The app can be dark while the system is not, so the colours decide. */
val ColorScheme.isDark: Boolean get() = background.luminance() < .5f

/** Which of the two looks is shown. */
enum class DarkMode { SYSTEM, LIGHT, DARK }

/** Whether [Accent.SYSTEM] can be offered. */
fun dynamicPaletteAvailable(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.S

/**
 * [darkMode] and [accent] take effect at once, the colours cross over (see ThemeMotion.kt). The colours that tell about
 * safety (green, warning, star) are [MailColors] and never follow the accent: green must stay green.
 */
@Composable
fun PrudiiTheme(darkMode: DarkMode = DarkMode.SYSTEM, accent: Accent = Accent.TERRACOTTA, appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val dark = when (darkMode) {
        DarkMode.SYSTEM -> isSystemInDarkTheme()
        DarkMode.LIGHT -> false
        DarkMode.DARK -> true
    }
    val context = LocalContext.current
    // A new configuration may bring new wallpaper colours.
    val target = remember(context, LocalConfiguration.current, dark, accent) {
        val scheme = when {
            accent == Accent.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> wallpaperScheme(context, dark)
            else -> (if (dark) DarkScheme else LightScheme).let { base -> accent.colors(dark)?.let(base::withAccent) ?: base }
        }
        Look(dark, accent, scheme, if (dark) DarkMail else LightMail)
    }
    val reduced = rememberReducedMotion()
    val look = crossOver(target, reduced)
    CompositionLocalProvider(
        LocalMailColors provides look.mail,
        LocalAppearance provides appearance,
        LocalDarkTheme provides dark,
        LocalReducedMotion provides reduced,
    ) {
        MaterialTheme(look.scheme, shapes = AppShapes, typography = AppTypography) {
            // Pages that only paint a background have no Surface: their text would stay black in the dark theme.
            CompositionLocalProvider(LocalContentColor provides look.scheme.onBackground, content = content)
        }
    }
}
