package com.prudii.mail.settings

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.Option
import com.prudii.mail.ui.PickRow
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.isDark
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun InboxRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    InboxPage(
        prefs, onBack, model::setSwipe, model::setHideStarred, model::setCountAllFolders,
        model::setCountCleanup, model::setCountStarred, model::setMailSort, modifier,
    )
}

/** Swiping with a sample to try it on, starred mails, the counts in the folder list and the order of the lists. */
@Composable
internal fun InboxPage(
    prefs: Preferences,
    onBack: (() -> Unit)?,
    onSwipe: (right: Boolean, SwipeAction) -> Unit,
    onHideStarred: (Boolean) -> Unit,
    onCountAll: (Boolean) -> Unit,
    onCountCleanup: (Boolean) -> Unit,
    onCountStarred: (Boolean) -> Unit,
    onSort: (MailSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The sample swipes once by itself after a new choice, to show what it does.
    var cue by remember { mutableStateOf<SwipeCue?>(null) }
    fun choose(right: Boolean, action: SwipeAction) {
        val before = if (right) prefs.swipeRight else prefs.swipeLeft
        onSwipe(right, action)
        if (action != before) cue = SwipeCue(right, (cue?.count ?: 0) + 1)
    }
    SettingsPane(stringResource(R.string.inbox_title), onBack, stringResource(R.string.settings_back), modifier) {
        PrudiiCard { SwipeDemo(prefs.swipeRight, prefs.swipeLeft, prefs.density, prefs.clock, cue) }
        Hint(stringResource(R.string.swipe_demo_hint))
        SectionLabel(stringResource(R.string.swipe_title))
        RowCard {
            PickRow(stringResource(R.string.swipe_right), swipeOptions(), prefs.swipeRight, icon = swipeIcon(prefs.swipeRight)) { choose(true, it) }
            PickRow(stringResource(R.string.swipe_left), swipeOptions(), prefs.swipeLeft, icon = swipeIcon(prefs.swipeLeft)) { choose(false, it) }
        }
        SectionLabel(stringResource(R.string.inbox_sort_title))
        RowCard {
            val sorts = listOf(
                MailSort.DATE_DESC to R.string.sort_date_desc, MailSort.DATE_ASC to R.string.sort_date_asc,
                MailSort.SENDER_ASC to R.string.sort_sender_asc, MailSort.SENDER_DESC to R.string.sort_sender_desc,
                MailSort.SUBJECT_ASC to R.string.sort_subject_asc, MailSort.SUBJECT_DESC to R.string.sort_subject_desc,
            ).map { (sort, title) -> Option(sort, stringResource(title)) }
            PickRow(stringResource(R.string.inbox_sort_title), sorts, prefs.mailSort, icon = PrudiiIcons.Order, onSelect = onSort)
        }
        SectionLabel(stringResource(R.string.inbox_starred_title))
        RowCard {
            switchRow(stringResource(R.string.display_hide_starred), stringResource(R.string.display_hide_starred_text), prefs.hideStarred, onChange = onHideStarred)
        }
        SectionLabel(stringResource(R.string.inbox_counts_title))
        RowCard {
            switchRow(stringResource(R.string.inbox_count_all), stringResource(R.string.inbox_count_all_text), prefs.countAllFolders, onChange = onCountAll)
            switchRow(stringResource(R.string.inbox_count_cleanup), stringResource(R.string.inbox_count_cleanup_text), prefs.countCleanup, onChange = onCountCleanup)
            switchRow(stringResource(R.string.inbox_count_starred), stringResource(R.string.inbox_count_starred_text), prefs.countStarred, onChange = onCountStarred)
        }
    }
}

@Composable
private fun swipeOptions() = SwipeAction.entries.map { Option(it, stringResource(swipeName(it)), icon = swipeIcon(it)) }

internal fun swipeName(action: SwipeAction): Int = when (action) {
    SwipeAction.ARCHIVE -> R.string.swipe_archive
    SwipeAction.DELETE -> R.string.swipe_delete
    SwipeAction.MARK_READ -> R.string.swipe_read
    SwipeAction.NOTHING -> R.string.swipe_nothing
}

internal fun swipeIcon(action: SwipeAction): Int = when (action) {
    SwipeAction.ARCHIVE -> PrudiiIcons.Archive
    SwipeAction.DELETE -> PrudiiIcons.Trash
    SwipeAction.MARK_READ -> PrudiiIcons.MailOpen
    SwipeAction.NOTHING -> PrudiiIcons.Nothing
}

/** A quiet line below a card. */
@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Asks the sample to swipe to one side by itself; a new [count] is a new request. */
internal class SwipeCue(val right: Boolean, val count: Int)

/** The row has to go this far, as a part of its width, before the action counts. */
internal const val TRIGGER = 0.3f

/** Whether letting go at [offset] (positive: to the right) in a row of [width] triggers the action. */
internal fun triggers(offset: Float, width: Float): Boolean = width > 0f && abs(offset) >= width * TRIGGER - 0.001f

/**
 * A sample mail to swipe in both directions. It shows icon, colour and text of the chosen action behind it, triggers from
 * [TRIGGER] of its width on and comes back; what it does changes nothing. A side set to nothing does not move. With reduced
 * motion the row stays where it is and the action appears by fading.
 */
@Composable
internal fun SwipeDemo(
    right: SwipeAction,
    left: SwipeAction,
    density: Density,
    clock: ClockMode,
    cue: SwipeCue?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val rightNow by rememberUpdatedState(right)
    val leftNow by rememberUpdatedState(left)
    var width by remember { mutableIntStateOf(0) }
    var offset by remember { mutableFloatStateOf(0f) }
    var side by remember { mutableIntStateOf(1) }
    var veil by remember { mutableFloatStateOf(0f) }
    var running by remember { mutableStateOf<Job?>(null) }
    fun action(direction: Int) = if (direction > 0) rightNow else leftNow

    suspend fun settle(from: Float, to: Float, tween: Boolean) {
        animate(from, to, animationSpec = if (tween) tween(160) else PrudiiMotion.room(.5f)) { value, _ -> offset = value }
    }

    /** The action goes off: the row flies out and comes back, or only the colour shows. */
    suspend fun fire(direction: Int) {
        side = direction
        if (reduced) {
            offset = 0f
            animate(veil, 1f, animationSpec = tween(FADE_MILLIS)) { value, _ -> veil = value }
            delay(335)
            animate(veil, 0f, animationSpec = tween(FADE_MILLIS)) { value, _ -> veil = value }
        } else {
            settle(offset, direction * width.toFloat(), tween = true)
            delay(235)
            settle(offset, 0f, tween = false)
        }
    }

    LaunchedEffect(cue?.count) {
        val request = cue ?: return@LaunchedEffect
        val direction = if (request.right) 1 else -1
        if (action(direction) == SwipeAction.NOTHING || width == 0) return@LaunchedEffect
        delay(255) // the sheet with the choice is closing
        running?.cancel()
        running = launch { fire(direction) }
    }

    val drag = rememberDraggableState { delta ->
        var next = offset + delta
        if (next > 0f && right == SwipeAction.NOTHING || next < 0f && left == SwipeAction.NOTHING) next = 0f
        offset = next.coerceIn(-width.toFloat(), width.toFloat())
        if (offset != 0f) side = if (offset > 0f) 1 else -1
    }
    val shown = action(side)
    val ground = scheme.run { if (isDark) surfaceContainerLow else surfaceContainerLowest }
    val (back, ink) = when (shown) {
        SwipeAction.ARCHIVE, SwipeAction.MARK_READ -> scheme.primaryContainer to scheme.onPrimaryContainer
        SwipeAction.DELETE -> scheme.errorContainer to scheme.onErrorContainer
        SwipeAction.NOTHING -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    val label = stringResource(R.string.swipe_demo)
    Box(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clipToBounds().onSizeChanged { width = it.width }
            .semantics { contentDescription = label }
            .draggable(
                drag, Orientation.Horizontal, enabled = right != SwipeAction.NOTHING || left != SwipeAction.NOTHING,
                onDragStarted = { running?.cancel() },
                onDragStopped = {
                    val to = offset
                    running = scope.launch {
                        if (triggers(to, width.toFloat())) fire(if (to > 0f) 1 else -1) else settle(to, 0f, tween = false)
                    }
                },
            ),
    ) {
        // Behind the row. Without motion it fades in and out; with motion it is there as soon as the row has left its place.
        val seen = if (reduced) veil else (abs(offset) / with(LocalDensity.current) { 24.dp.toPx() }).coerceIn(0f, 1f)
        Box(
            Modifier.matchParentSize().graphicsLayer { alpha = seen }.background(back).clearAndSetSemantics {}.padding(horizontal = 20.dp),
            contentAlignment = if (side > 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(swipeIcon(shown)), null, Modifier.size(22.dp), tint = ink)
                Text(
                    stringResource(swipeName(shown)), Modifier.padding(start = 10.dp), color = ink, textAlign = TextAlign.Start,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
        SampleMail(
            density, clock,
            Modifier.heightIn(min = DEMO_HEIGHT).graphicsLayer { translationX = offset }.background(ground),
        )
    }
}

private val DEMO_HEIGHT = 76.dp
