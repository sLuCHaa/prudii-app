package com.prudii.mail.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * The accent colour. The nine colours are those of the desktop (`src/lib/accents.ts`); [SYSTEM] takes the colours of
 * the wallpaper (Android 12 and up) and has no colour of its own. The names are the ones the old palette setting kept.
 */
enum class Accent(val rgb: Int?) {
    TERRACOTTA(0xB4522E),
    BLUE(0x3B82F6),
    PURPLE(0x8B5CF6),
    GREEN(0x10B981),
    TEAL(0x14B8A6),
    ORANGE(0xF97316),
    PINK(0xEC4899),
    RED(0xEF4444),
    AMBER(0xF59E0B),
    SYSTEM(null),
}

/** The colours an accent changes in the scheme. */
data class AccentColors(
    val primary: Color,
    val onPrimary: Color,
    val container: Color,
    val onContainer: Color,
    val inversePrimary: Color,
)

private val InkLight = Color(0xFF18181B)
private val GroundDark = Color(0xFF121214)

/** The WCAG contrast of two opaque colours, 1 to 21. */
fun contrast(a: Color, b: Color): Float {
    val hi = maxOf(a.luminance(), b.luminance())
    val lo = minOf(a.luminance(), b.luminance())
    return (hi + 0.05f) / (lo + 0.05f)
}

/** Text on the accent needs this much. */
const val MIN_CONTRAST = 4.5f

private fun mix(from: Color, to: Color, part: Float) = Color(
    red = from.red + (to.red - from.red) * part,
    green = from.green + (to.green - from.green) * part,
    blue = from.blue + (to.blue - from.blue) * part,
)

/** The first colour on the way from [from] to [to] that [ok] accepts; [to] itself at the end. */
private fun shift(from: Color, to: Color, ok: (Color) -> Boolean): Color {
    for (step in 0..STEPS) {
        val candidate = mix(from, to, step / STEPS.toFloat())
        if (ok(candidate)) return candidate
    }
    return to
}

private const val STEPS = 40

/** Null for [Accent.SYSTEM]. Terracotta keeps the colours of the design; the others are derived from the desktop colour. */
fun Accent.colors(dark: Boolean): AccentColors? {
    val base = Color((rgb ?: return null) or 0xFF000000.toInt())
    if (this == Accent.TERRACOTTA) return if (dark) {
        AccentColors(Color(0xFFE0764C), InkLight, Color(0xFF3A2620), Color(0xFFEBA68B), Color(0xFFB4522E))
    } else {
        AccentColors(Color(0xFFB4522E), Color.White, Color(0xFFFCF3F0), Color(0xFF632D19), Color(0xFFE0764C))
    }
    val white = Color.White
    val black = Color.Black
    return if (dark) {
        val container = mix(base, GroundDark, 0.78f)
        val primary = shift(base, white) { contrast(InkLight, it) >= MIN_CONTRAST && contrast(it, container) >= MIN_CONTRAST }
        val onContainer = shift(base, white) { contrast(it, container) >= MIN_CONTRAST }
        val light = shift(base, black) { contrast(white, it) >= MIN_CONTRAST && contrast(it, DarkScheme.inverseSurface) >= MIN_CONTRAST }
        AccentColors(primary, InkLight, container, onContainer, light)
    } else {
        val container = mix(base, white, 0.88f)
        val primary = shift(base, black) { contrast(white, it) >= MIN_CONTRAST && contrast(it, container) >= MIN_CONTRAST }
        val onContainer = shift(base, black) { contrast(it, container) >= MIN_CONTRAST }
        AccentColors(primary, white, container, onContainer, shift(base, white) { contrast(InkLight, it) >= MIN_CONTRAST && contrast(it, LightScheme.inverseSurface) >= MIN_CONTRAST })
    }
}

/** [scheme] with the accent's colours. Safety colours are in [MailColors] and never change. */
internal fun ColorScheme.withAccent(colors: AccentColors) = copy(
    primary = colors.primary, onPrimary = colors.onPrimary,
    primaryContainer = colors.container, onPrimaryContainer = colors.onContainer,
    secondaryContainer = colors.container, onSecondaryContainer = colors.onContainer,
    inversePrimary = colors.inversePrimary,
)

/** Height of a mail row at least; the text may make it taller. */
enum class Density(val rowDp: Int) { COMPACT(74), MEDIUM(82), SPACIOUS(94) }

/** How times are written: as the device does, or with 12 or 24 hours. */
enum class ClockMode { SYSTEM, H12, H24 }

/** Size of the text of a mail, in percent. */
enum class MailTextSize(val percent: Int) { P100(100), P115(115), P130(130), P150(150) }

/** Whether the dark look is shown after the setting is applied (forced light or dark, or the system's); set by [PrudiiTheme]. */
val LocalDarkTheme = staticCompositionLocalOf { false }

/** What the look settings change besides the colours; set by [PrudiiTheme]. */
data class Appearance(
    val density: Density = Density.MEDIUM,
    val clock: ClockMode = ClockMode.SYSTEM,
    val mailTextSize: MailTextSize = MailTextSize.P100,
)

val LocalAppearance = staticCompositionLocalOf { Appearance() }
