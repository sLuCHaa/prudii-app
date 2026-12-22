package com.prudii.mail.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class MailColorsTest {
    @Test
    fun lightTextIsReadable() = check(LightScheme, LightMail)

    @Test
    fun darkTextIsReadable() = check(DarkScheme, DarkMail)

    private fun check(s: ColorScheme, m: MailColors) {
        val grounds = mapOf("surface" to s.surface, "surfaceContainer" to s.surfaceContainer)
        val onGrounds = mapOf(
            "onSurface" to s.onSurface,
            "onSurfaceVariant" to s.onSurfaceVariant,
            "textFaint" to m.textFaint,
            "primary" to s.primary,
            "error" to s.error,
            "star" to m.star,
            "signal" to m.signal,
            "warning" to m.warning,
        )
        val pairs = grounds.flatMap { (g, ground) -> onGrounds.map { (t, text) -> Triple("$t on $g", text, ground) } } +
            // Selected rows, the banners and the menu.
            mapOf(
                "primaryContainer" to s.primaryContainer,
                "warningContainer" to m.warningContainer,
                "errorContainer" to s.errorContainer,
                "menu" to m.menu,
            ).flatMap { (g, ground) ->
                listOf(
                    Triple("onSurface on $g", s.onSurface, ground),
                    Triple("onSurfaceVariant on $g", s.onSurfaceVariant, ground),
                )
            } +
            listOf(
                Triple("onSecondary", s.onSecondary, s.secondary),
                Triple("onTertiary", s.onTertiary, s.tertiary),
                Triple("secondary on surface", s.secondary, s.surface),
                Triple("tertiary on surface", s.tertiary, s.surface),
                Triple("onPrimary", s.onPrimary, s.primary),
                Triple("onPrimaryContainer", s.onPrimaryContainer, s.primaryContainer),
                Triple("onSecondaryContainer", s.onSecondaryContainer, s.secondaryContainer),
                Triple("onTertiaryContainer", s.onTertiaryContainer, s.tertiaryContainer),
                Triple("onError", s.onError, s.error),
                Triple("onErrorContainer", s.onErrorContainer, s.errorContainer),
                Triple("inverseOnSurface", s.inverseOnSurface, s.inverseSurface),
                Triple("inversePrimary", s.inversePrimary, s.inverseSurface),
                Triple("signal on signalContainer", m.signal, m.signalContainer),
                Triple("warning on warningContainer", m.warning, m.warningContainer),
            )
        val bad = pairs.mapNotNull { (name, text, ground) ->
            val ratio = contrast(text, ground)
            "$name $ratio".takeIf { ratio < 4.5f }
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    private fun contrast(a: Color, b: Color): Float {
        val (low, high) = listOf(a.luminance(), b.luminance()).sorted()
        return (high + 0.05f) / (low + 0.05f)
    }
}
