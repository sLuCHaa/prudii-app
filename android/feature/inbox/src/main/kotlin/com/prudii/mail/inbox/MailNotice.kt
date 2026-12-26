package com.prudii.mail.inbox

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.sync.UNDO_MILLIS
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.inert
import kotlinx.coroutines.delay

private const val READING_MILLIS = 8_000L

/** Test tag of a bar that is going. */
internal const val LEAVING_NOTICE = "leaving-notice"

private const val BAR_LEAVES = 100
private const val BAR_SEEN = 60
private val BarComesFrom = 90.dp
private val BarGoesTo = 40.dp

/** Where mails went. */
internal enum class Went { ARCHIVE, ALL_MAIL, ARCHIVE_OR_ALL_MAIL, TRASH, DELETED, FOLDER }

/** Told at the bottom for a while. Not data classes: the same words twice are still two notices. */
sealed class Notice(internal val at: Long) {
    /** Can be taken back. */
    internal class Moved(val went: Went, val opIds: List<Long>, at: Long, val local: Boolean = false) : Notice(at)

    /**
     * [back] of [total] mails were taken back. The server has not confirmed [open] of the others; the rest has arrived.
     * [local]: all the mails are on this device only, so no text names a server.
     */
    internal class Late(val went: Went, val back: Int, val open: Int, val total: Int, at: Long, val local: Boolean = false) : Notice(at)

    /** The trash is being emptied; [waiting]: the device is offline, so it happens once there is a connection. */
    internal class Emptied(val waiting: Boolean, at: Long) : Notice(at)

    /** Nothing was moved; [several]: only some of the accounts lack the folder. */
    internal class NoFolder(val role: FolderRole, val several: Boolean, at: Long) : Notice(at)
}

/**
 * The place of the bar at the bottom: it comes from below when there is a [notice], and goes when there is none or another one.
 * [onHeight] hears how high it is, 0 without a bar. The [bar] hears whether it is still here; one that goes can only be looked at.
 */
@Composable
fun <T : Any> MovingBar(
    notice: T?,
    modifier: Modifier = Modifier,
    onHeight: (Int) -> Unit = {},
    bar: @Composable (notice: T, here: Boolean) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    LaunchedEffect(notice == null) { if (notice == null) onHeight(0) }
    AnimatedContent(notice, modifier, { density.noticeChange(reduced) }, Alignment.BottomCenter, "notice") { its ->
        if (its == null) return@AnimatedContent
        val here = its == notice
        var height by remember { mutableIntStateOf(0) }
        LaunchedEffect(here, height) { if (here) onHeight(height) }
        Box(Modifier.inert(!here, LEAVING_NOTICE).onSizeChanged { height = it.height }) { bar(its, here) }
    }
}

private fun Density.noticeChange(reduced: Boolean): ContentTransform {
    if (reduced) return ContentTransform(fadeIn(tween(FADE_MILLIS)), fadeOut(tween(FADE_MILLIS)), sizeTransform = null)
    val (from, to) = BarComesFrom.roundToPx() to BarGoesTo.roundToPx()
    val comes = slideInVertically(PrudiiMotion.fast(IntOffset.VisibilityThreshold)) { from } + fadeIn(tween(BAR_SEEN, easing = LinearEasing))
    val goes = slideOutVertically(tween(BAR_LEAVES, easing = PrudiiMotion.Accelerate)) { to } +
        fadeOut(tween(BAR_LEAVES, easing = PrudiiMotion.Accelerate))
    return ContentTransform(comes, goes, sizeTransform = null)
}

@Composable
internal fun NoticeBar(notice: Notice, model: InboxViewModel, modifier: Modifier = Modifier) {
    val accessibility = LocalAccessibilityManager.current
    val undo = notice is Notice.Moved
    LaunchedEffect(notice) {
        val usual = if (undo) UNDO_MILLIS else READING_MILLIS
        val shown = accessibility?.calculateRecommendedTimeoutMillis(usual, containsIcons = true, containsText = true, containsControls = undo) ?: usual
        // Turning the device does not start the time again.
        delay(shown - model.age(notice).coerceIn(0, shown))
        model.hide(notice)
    }
    Surface(
        modifier.widthIn(max = 560.dp).fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = if (undo) 4.dp else 16.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Icon(painterResource(notice.icon()), null)
            Text(
                notice.text(),
                Modifier.weight(1f).padding(vertical = 13.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
            )
            if (notice is Notice.Moved) {
                TextButton(
                    { model.undo(notice) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inverseOnSurface),
                ) {
                    Text(
                        stringResource(R.string.undo),
                        fontWeight = FontWeight.Bold,
                        textDecoration = TextDecoration.Underline,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

private fun Notice.icon() = when (this) {
    is Notice.Moved -> went.icon
    is Notice.Late -> went.icon
    is Notice.NoFolder -> PrudiiIcons.Warning
    is Notice.Emptied -> PrudiiIcons.Trash
}

private val Went.icon
    get() = when (this) {
        Went.ARCHIVE, Went.ALL_MAIL, Went.ARCHIVE_OR_ALL_MAIL -> PrudiiIcons.Archive
        Went.TRASH, Went.DELETED -> PrudiiIcons.Trash
        Went.FOLDER -> PrudiiIcons.Folder
    }

@Composable
private fun Notice.text(): String = when (this) {
    is Notice.Moved -> {
        val (one, many) = when (went) {
            Went.ARCHIVE, Went.ALL_MAIL, Went.ARCHIVE_OR_ALL_MAIL -> R.string.archived to R.plurals.archived_many
            Went.TRASH -> R.string.trashed to R.plurals.trashed_many
            Went.DELETED -> R.string.deleted to R.plurals.deleted_many
            Went.FOLDER -> R.string.moved to R.plurals.moved_many
        }
        if (opIds.size == 1) stringResource(one) else pluralStringResource(many, opIds.size, opIds.size)
    }
    // Where the mails are is only known once the server has confirmed it.
    is Notice.Late -> if (open > 0) {
        if (back == 0) stringResource(if (local) R.string.late_open_local else R.string.late_open)
        else stringResource(if (local) R.string.late_open_partly_local else R.string.late_open_partly, back, total)
    } else {
        val place = went.place(many = total - back > 1)
        val text = if (back == 0) stringResource(if (local) R.string.late_local else R.string.late, place)
        else stringResource(if (local) R.string.late_partly_local else R.string.late_partly, back, total, place)
        text.trim()
    }
    is Notice.Emptied -> stringResource(if (waiting) R.string.empty_trash_waiting else R.string.empty_trash_started)
    is Notice.NoFolder -> stringResource(
        when {
            role == FolderRole.TRASH -> if (several) R.string.no_trash_some else R.string.no_trash
            else -> if (several) R.string.no_archive_some else R.string.no_archive
        },
    )
}

@Composable
private fun Went.place(many: Boolean): String = when (this) {
    Went.ARCHIVE -> stringResource(if (many) R.string.late_archive_many else R.string.late_archive)
    Went.ALL_MAIL -> stringResource(if (many) R.string.late_all_many else R.string.late_all)
    // Which of the mails is where is not known.
    Went.ARCHIVE_OR_ALL_MAIL -> ""
    Went.TRASH -> stringResource(if (many) R.string.late_trash_many else R.string.late_trash)
    Went.DELETED -> stringResource(if (many) R.string.late_deleted_many else R.string.late_deleted)
    Went.FOLDER -> stringResource(if (many) R.string.late_folder_many else R.string.late_folder)
}

/**
 * A one-line bar at the bottom, with an optional action, that goes after [millis] (longer with the accessibility timeout).
 * [key] starts the time again; [shownFor] is how long it has been there (a turn of the screen does not restart it).
 */
@Composable
fun MessageBar(
    text: String,
    icon: Int,
    key: Any,
    millis: Long,
    shownFor: Long,
    onTimeout: () -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(key) {
        val shown = accessibility?.calculateRecommendedTimeoutMillis(millis, containsIcons = true, containsText = true, containsControls = actionLabel != null) ?: millis
        delay(shown - shownFor.coerceIn(0, shown))
        onTimeout()
    }
    Surface(
        modifier.widthIn(max = 560.dp).fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = if (actionLabel != null) 4.dp else 16.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null)
            Text(
                text,
                Modifier.weight(1f).padding(vertical = 13.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
            )
            if (actionLabel != null) {
                TextButton(
                    onAction,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inverseOnSurface),
                ) {
                    Text(actionLabel, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
