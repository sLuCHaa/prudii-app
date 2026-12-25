package com.prudii.mail.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import com.prudii.mail.ui.isDark
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.MailTextSize
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import kotlin.math.roundToInt

@Composable
fun ReadingRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    ReadingPage(
        prefs, state?.accounts.orEmpty(), onBack, model::setRemoteImages, model::setStripTracking, model::setMailTextSize, modifier,
    )
}

/**
 * Size of the text of a mail with a sample that grows with it, pictures from the internet per account and links without
 * tracking. Trackers in mails are always blocked: a note, no switch.
 */
@Composable
internal fun ReadingPage(
    prefs: Preferences,
    accounts: List<SettingsAccount>,
    onBack: (() -> Unit)?,
    onImages: (String, Boolean) -> Unit,
    onStrip: (Boolean) -> Unit,
    onTextSize: (MailTextSize) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsPane(stringResource(R.string.page_reading), onBack, stringResource(R.string.settings_back), modifier) {
        RowCard {
            block { TextSample(prefs.mailTextSize, prefs.clock) }
            block { TextSizeBlock(prefs.mailTextSize, onTextSize) }
        }
        SectionLabel(stringResource(R.string.privacy_title))
        NoteCard(NoteKind.GOOD, PrudiiIcons.Protected, null, stringResource(R.string.privacy_trackers))
        Column(Modifier.padding(top = 12.dp)) {
            RowCard {
                switchRow(stringResource(R.string.privacy_strip_links), stringResource(R.string.privacy_strip_links_text), prefs.stripTracking, onChange = onStrip)
            }
        }
        SectionLabel(stringResource(R.string.privacy_images_title))
        if (accounts.isNotEmpty()) {
            RowCard {
                for (account in accounts) {
                    switchRow(
                        account.title, account.address, account.remoteImages,
                        leading = { AccountCircle(account.title, account.color, 40.dp) },
                    ) { onImages(account.id, it) }
                }
            }
        }
        Hint(stringResource(R.string.privacy_images_text))
    }
}

/** The text of a made-up mail in the size the mail will have; hidden from screen readers. */
@Composable
private fun TextSample(size: MailTextSize, clock: com.prudii.mail.ui.ClockMode) {
    val context = LocalContext.current
    val time = remember(clock, context) { sampleTime(context, clock) }
    // The size is a size, not a fade: with less motion it jumps.
    val grown by animateFloatAsState(
        16f * size.percent / 100f, if (LocalReducedMotion.current) snap() else PrudiiMotion.room(.01f), label = "sample size",
    )
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = grown.sp, lineHeight = (grown * 1.5f).sp)
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy((grown / 2f).dp)) {
        Text(stringResource(R.string.sample_read_hello), style = style)
        Text(stringResource(R.string.sample_read_body, time), style = style)
    }
}

@Composable
private fun TextSizeBlock(selected: MailTextSize, onSelect: (MailTextSize) -> Unit) {
    val sizes = MailTextSize.entries
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.reading_text_size), Modifier.weight(1f).clearAndSetSemantics {},
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.5.sp),
        )
        Text(
            stringResource(R.string.reading_text_size_percent, selected.percent), Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.titleSmall, color = scheme.primary,
        )
    }
    StepSlider(
        stringResource(R.string.reading_text_size), sizes.indexOf(selected), sizes.size,
        { stringResource(R.string.reading_text_size_percent, sizes[it].percent) },
    ) { onSelect(sizes[it]) }
    Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
        for (size in sizes) {
            Text(
                stringResource(R.string.reading_text_size_percent, size.percent), Modifier.weight(1f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = if (size == selected) scheme.primary else scheme.onSurfaceVariant,
                fontWeight = if (size == selected) FontWeight.SemiBold else null,
            )
        }
    }
    Hint(stringResource(R.string.reading_text_size_text), Modifier.padding(start = 0.dp, end = 0.dp, top = 10.dp))
}

/** The knob of a [StepSlider]. */
private val Knob = 26.dp

/** The place of step [index] of [steps] along the track, as a part of its width. Every step has the same share. */
internal fun stepCentre(index: Int, steps: Int): Float = (index + 0.5f) / steps

/** The step a touch at [x] of [width] means; right to left, the first step lies at the right. */
internal fun stepAt(x: Float, width: Float, steps: Int, rtl: Boolean): Int {
    if (width <= 0f) return 0
    val part = (x / width).coerceIn(0f, 0.9999f)
    return ((if (rtl) 1f - part else part) * steps).toInt().coerceIn(0, steps - 1)
}

/**
 * A few steps on a line with a knob that moves between them: it can be dragged and touched anywhere. For screen readers it
 * is one value with the steps named by [valueText] (they can set it), for a keyboard the arrows move it.
 */
@Composable
internal fun StepSlider(label: String, index: Int, steps: Int, valueText: @Composable (Int) -> String, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reduced = LocalReducedMotion.current
    val way by animateFloatAsState(stepCentre(index, steps), if (reduced) snap() else PrudiiMotion.room(.001f), label = "knob")
    val current by rememberUpdatedState(index)
    val choose by rememberUpdatedState(onSelect)
    val spoken = valueText(index)
    val step = { by: Int -> (current + by).coerceIn(0, steps - 1).also { if (it != current) choose(it) } }
    Box(
        Modifier.fillMaxWidth().height(48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = spoken
                progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..(steps - 1).toFloat(), steps - 2)
                setProgress { value ->
                    val to = value.roundToInt().coerceIn(0, steps - 1)
                    if (to != current) choose(to)
                    true
                }
            }
            .onKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (it.key) {
                    Key.DirectionRight -> { step(if (rtl) -1 else 1); true }
                    Key.DirectionLeft -> { step(if (rtl) 1 else -1); true }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(steps, rtl) {
                detectTapGestures { choose(stepAt(it.x, size.width.toFloat(), steps, rtl)) }
            }
            .pointerInput(steps, rtl) {
                detectHorizontalDragGestures { change, _ ->
                    val to = stepAt(change.position.x, size.width.toFloat(), steps, rtl)
                    if (to != current) choose(to)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val line = scheme.onSurface.copy(alpha = .14f)
        // The line runs from the first step to the last; the dots mark the steps.
        Row(Modifier.fillMaxWidth().height(4.dp).clearAndSetSemantics {}) {
            Box(Modifier.weight(.5f))
            Box(Modifier.weight(steps - 1f).height(4.dp).background(line, CircleShape))
            Box(Modifier.weight(.5f))
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            repeat(steps) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(8.dp).background(scheme.outline, CircleShape))
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().clearAndSetSemantics {}.layout { measurable, constraints ->
                val knob = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, knob.height) {
                    val part = if (rtl) 1f - way else way
                    knob.place((part * constraints.maxWidth - knob.width / 2f).roundToInt(), 0)
                }
            },
        ) {
            // A ring in the colour of the card around the knob, and a soft shadow.
            Box(
                Modifier.size(Knob + 10.dp)
                    .shadow(4.dp, CircleShape, ambientColor = scheme.onSurface, spotColor = scheme.onSurface)
                    .background(scheme.surfaceContainerLowest.takeIf { !scheme.isDark } ?: scheme.surfaceContainerLow, CircleShape)
                    .padding(5.dp)
                    .background(scheme.primary, CircleShape),
            )
        }
    }
}
