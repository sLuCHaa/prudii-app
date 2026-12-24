package com.prudii.mail.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

private const val LOOK_MILLIS = 240

/** All colours of the app for one choice of [dark] and [palette]. */
internal class Look(val dark: Boolean, val palette: Palette, val scheme: ColorScheme, val mail: MailColors)

/**
 * The look to show on the way to [target]. The first one is there at once; another choice crosses over from what is seen,
 * also when it comes halfway. The theme's colours are static locals, so each frame of these 240 ms composes the whole
 * screen anew: one value drives them all, and nothing runs after it.
 */
@Composable
internal fun crossOver(target: Look, reduced: Boolean): Look {
    var shown by remember { mutableStateOf(target) }
    LaunchedEffect(target, reduced) {
        val from = shown
        if (from === target) return@LaunchedEffect
        if (!reduced && (from.dark != target.dark || from.palette != target.palette)) {
            animate(0f, 1f, animationSpec = tween(LOOK_MILLIS, easing = PrudiiMotion.Standard)) { part, _ -> shown = mix(from, target, part) }
        }
        shown = target
    }
    return if (reduced) target else shown
}

// The "fixed" roles, which the app does not use, are those of the new look from the start.
private fun mix(from: Look, to: Look, part: Float): Look {
    fun of(role: ColorScheme.() -> Color) = lerp(from.scheme.role(), to.scheme.role(), part)
    fun ofMail(role: MailColors.() -> Color) = lerp(from.mail.role(), to.mail.role(), part)
    return Look(
        to.dark,
        to.palette,
        to.scheme.copy(
            primary = of { primary },
            onPrimary = of { onPrimary },
            primaryContainer = of { primaryContainer },
            onPrimaryContainer = of { onPrimaryContainer },
            inversePrimary = of { inversePrimary },
            secondary = of { secondary },
            onSecondary = of { onSecondary },
            secondaryContainer = of { secondaryContainer },
            onSecondaryContainer = of { onSecondaryContainer },
            tertiary = of { tertiary },
            onTertiary = of { onTertiary },
            tertiaryContainer = of { tertiaryContainer },
            onTertiaryContainer = of { onTertiaryContainer },
            background = of { background },
            onBackground = of { onBackground },
            surface = of { surface },
            onSurface = of { onSurface },
            surfaceVariant = of { surfaceVariant },
            onSurfaceVariant = of { onSurfaceVariant },
            surfaceTint = of { surfaceTint },
            inverseSurface = of { inverseSurface },
            inverseOnSurface = of { inverseOnSurface },
            error = of { error },
            onError = of { onError },
            errorContainer = of { errorContainer },
            onErrorContainer = of { onErrorContainer },
            outline = of { outline },
            outlineVariant = of { outlineVariant },
            scrim = of { scrim },
            surfaceBright = of { surfaceBright },
            surfaceDim = of { surfaceDim },
            surfaceContainer = of { surfaceContainer },
            surfaceContainerHigh = of { surfaceContainerHigh },
            surfaceContainerHighest = of { surfaceContainerHighest },
            surfaceContainerLow = of { surfaceContainerLow },
            surfaceContainerLowest = of { surfaceContainerLowest },
        ),
        MailColors(
            star = ofMail { star },
            signal = ofMail { signal },
            signalContainer = ofMail { signalContainer },
            warning = ofMail { warning },
            warningContainer = ofMail { warningContainer },
            textFaint = ofMail { textFaint },
            menu = ofMail { menu },
        ),
    )
}
