package com.prudii.mail.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.WholeWords
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.ColorChoice
import com.prudii.mail.ui.ColorCircles
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.LocalDarkTheme
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.Segments
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.colors

@Composable
fun LookRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    LookPage(
        prefs, onBack, model::setDarkMode, model::setAccent, model::setDensity, model::setClock, model::openLanguageSettings, modifier,
    )
}

/**
 * Dark mode, accent colour, row height, time format and language, with a list of three made-up mails above that follows
 * them. "From the wallpaper" is offered only where Android has it; safety colours never follow the accent.
 */
@Composable
internal fun LookPage(
    prefs: Preferences,
    onBack: (() -> Unit)?,
    onDarkMode: (DarkMode) -> Unit,
    onAccent: (Accent) -> Unit,
    onDensity: (Density) -> Unit = {},
    onClock: (ClockMode) -> Unit = {},
    onLanguage: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SettingsPane(stringResource(R.string.display_title), onBack, stringResource(R.string.settings_back), modifier) {
        ListPreview(prefs.density, prefs.clock)
        SectionLabel(stringResource(R.string.display_dark_mode))
        RowCard { block { ModeTiles(prefs.darkMode, prefs.accent, onDarkMode) } }
        SectionLabel(stringResource(R.string.display_palette))
        RowCard { block { Colours(prefs, onAccent) } }
        Hint(stringResource(R.string.display_green_note))
        SectionLabel(stringResource(R.string.display_list))
        RowCard {
            block {
                Label(stringResource(R.string.display_density), null)
                Segments(
                    listOf(
                        Density.COMPACT to stringResource(R.string.display_density_compact),
                        Density.MEDIUM to stringResource(R.string.display_density_medium),
                        Density.SPACIOUS to stringResource(R.string.display_density_spacious),
                    ),
                    prefs.density, stringResource(R.string.display_density), onDensity,
                )
            }
            block {
                Label(stringResource(R.string.display_clock), null)
                Segments(
                    listOf(
                        ClockMode.SYSTEM to stringResource(R.string.display_clock_system),
                        ClockMode.H12 to stringResource(R.string.display_clock_12),
                        ClockMode.H24 to stringResource(R.string.display_clock_24),
                    ),
                    prefs.clock, stringResource(R.string.display_clock), onClock,
                )
            }
        }
        if (prefs.languageAvailable) {
            SectionLabel(stringResource(R.string.display_language))
            RowCard {
                row(
                    stringResource(R.string.display_language), stringResource(R.string.display_language_text), PrudiiIcons.Language,
                    trailing = {
                        Icon(painterResource(PrudiiIcons.OpenOutside), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                    },
                ) { onLanguage() }
            }
        }
    }
}

/** A title with the value beside it. */
@Composable
internal fun Label(title: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        if (value != null) Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Three mails as the list shows them, in the height and time of the choice; the colours and the mode are the page's own. The
 * card grows and shrinks with the height. Screen readers skip the mails; the choices below say it all.
 */
@Composable
private fun ListPreview(density: Density, clock: ClockMode) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val change: FiniteAnimationSpec<IntSize> = if (LocalReducedMotion.current) snap() else PrudiiMotion.room(IntSize.VisibilityThreshold)
    // The size change runs inside the card: outside, it would cut off the shadow at the rectangle.
    PrudiiCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().animateContentSize(change)) {
            SampleMail(density, clock)
            Box(Modifier.fillMaxWidth().height(1.dp).padding(start = 16.dp).background(line))
            SampleMail(density, clock, read = true)
            Box(Modifier.fillMaxWidth().height(1.dp).padding(start = 16.dp).background(line))
            SampleMail(density, clock, read = true)
        }
    }
}

// ---- Dark mode

private val MODES = listOf(DarkMode.SYSTEM, DarkMode.LIGHT, DarkMode.DARK)

private fun modeName(mode: DarkMode) = when (mode) {
    DarkMode.SYSTEM -> R.string.display_mode_system
    DarkMode.LIGHT -> R.string.display_mode_light
    DarkMode.DARK -> R.string.display_mode_dark
}

/** The three modes as small pictures of the list; "as the system" shows both, cut along the diagonal. */
@Composable
private fun ModeTiles(selected: DarkMode, accent: Accent, onSelect: (DarkMode) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (mode in MODES) {
            Mode(mode, mode == selected, accent, Modifier.weight(1f)) { onSelect(mode) }
        }
    }
}

@Composable
private fun Mode(mode: DarkMode, on: Boolean, accent: Accent, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val ring by animateFloatAsState(if (on) 1f else 0f, tween(if (reduced) 80 else 130), label = "mode ring")
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape).selectable(on, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(92.dp).clip(shape)
                .border(if (on) 2.5.dp else 1.dp, if (on) scheme.primary.copy(alpha = ring) else scheme.outlineVariant, shape),
        ) {
            val primary = { dark: Boolean -> accent.colors(dark)?.primary ?: scheme.primary }
            when (mode) {
                DarkMode.LIGHT -> miniList(false, primary(false))
                DarkMode.DARK -> miniList(true, primary(true))
                DarkMode.SYSTEM -> {
                    miniList(false, primary(false))
                    val half = Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    clipPath(half) { miniList(true, primary(true)) }
                }
            }
        }
        Text(
            stringResource(modeName(mode)), Modifier.padding(horizontal = 6.dp), textAlign = TextAlign.Center, color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            autoSize = WholeWords(13.5.sp),
        )
    }
}

private val InkLight = Color(0xFF18181B)
private val InkDark = Color(0xFFF4F4F5)

/**
 * A small list in the light or dark look, drawn on a 100 by 92 grid. The grounds are fixed (not from the theme): the picture
 * shows the other look, too.
 */
private fun DrawScope.miniList(dark: Boolean, accent: Color) {
    val ground = if (dark) Color(0xFF121214) else Color.White
    val line = if (dark) Color(0xFF3A3A40) else Color(0xFFE4E4E7)
    val text = if (dark) Color(0xFFA1A1AA) else Color(0xFF71717A)
    scale(size.width / 100f, size.height / 92f, Offset.Zero) {
        drawRect(ground, size = Size(100f, 92f))
        drawRoundRect(if (dark) InkDark else InkLight, Offset(10f, 11f), Size(38f, 7f), CornerRadius(3.5f))
        val rows = listOf(32f, 51f, 70f)
        val first = listOf(44f, 52f, 36f)
        val second = listOf(56f, 40f, 50f)
        rows.forEachIndexed { i, y ->
            drawCircle(if (i == 0) accent else line, 6.5f, Offset(17f, y + 4f))
            drawRoundRect(text, Offset(30f, y - 1f), Size(first[i], 4f), CornerRadius(2f))
            drawRoundRect(line, Offset(30f, y + 6f), Size(second[i], 4f), CornerRadius(2f))
        }
    }
}

// ---- Colours

@Composable
private fun Colours(prefs: Preferences, onAccent: (Accent) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val accents = Accent.entries.filter { it != Accent.SYSTEM || prefs.dynamicAvailable }
    val names = accents.map { stringResource(if (it == Accent.SYSTEM) R.string.sum_wallpaper else accentName(it)) }
    val at = accents.indexOf(prefs.accent).takeIf { it >= 0 }
    Label(stringResource(R.string.display_color), at?.let { names[it] })
    ColorCircles(
        accents.mapIndexed { i, accent ->
            // The wallpaper has no colour of its own: it shows the theme's while chosen, a neutral grey otherwise.
            val color = accent.colors(dark)?.primary ?: if (prefs.accent == Accent.SYSTEM) scheme.primary else scheme.outline
            ColorChoice(color, names[i])
        },
        at,
    ) { onAccent(accents[it]) }
}
