package com.prudii.mail.inbox

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.SwipeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiIcons

/** In Gmail, archiving means that a mail lies only in "All mail". */
internal val MailRow.canArchive get() = folder != FolderRole.ARCHIVE && folder != FolderRole.ALL
internal val MailRow.inTrash get() = folder == FolderRole.TRASH

/** A mail of the list with all that can be done with it: by swiping, by selecting it, and with TalkBack. */
@Composable
internal fun MailListRow(row: MailRow, time: String, state: InboxState, model: InboxViewModel, open: Boolean, onOpen: () -> Unit) {
    val selecting = state.selection.isNotEmpty()
    val sides by model.swipes.collectAsStateWithLifecycle()
    val toEnd = swipeOf(sides.right, row, selecting, model)
    val toStart = swipeOf(sides.left, row, selecting, model)
    val star = stringResource(starWord(row.starred))
    val read = stringResource(readWord(row.read))
    // What TalkBack offers matches what the swipes do.
    val readBySwipe = sides.right == SwipeAction.MARK_READ || sides.left == SwipeAction.MARK_READ
    val spoken = if (selecting) emptyList() else listOfNotNull(
        toEnd?.spoken(),
        toStart?.spoken(),
        CustomAccessibilityAction(star) { model.star(listOf(row), !row.starred); true },
        if (readBySwipe) null else CustomAccessibilityAction(read) { model.markRead(listOf(row), !row.read); true },
    )
    SwipeRow(toEnd, toStart, model.undone, onLeave = { model.makeRoom(back = false) }) {
        MailRowItem(
            row,
            time,
            if (state.names.size > 1) state.names[row.accountId] else null,
            onClick = { if (selecting) model.toggle(row) else onOpen() },
            onLongClick = if (selecting) null else ({ model.toggle(row) }),
            open = open && !selecting,
            chosen = if (selecting) row.id in state.selection else null,
            actions = spoken,
        )
    }
}

/** The swipe for [action]; null where there is nothing to swipe (nothing chosen, nothing to archive, selecting). */
@Composable
internal fun swipeOf(action: SwipeAction, row: MailRow, selecting: Boolean, model: InboxViewModel): Swipe? {
    if (selecting) return null
    val scheme = MaterialTheme.colorScheme
    return when (action) {
        SwipeAction.ARCHIVE -> if (!row.canArchive) null else Swipe(
            PrudiiIcons.Archive, stringResource(R.string.archive), scheme.primaryContainer, scheme.onPrimaryContainer,
        ) { model.archive(setOf(row.id)) }
        SwipeAction.DELETE -> Swipe(
            PrudiiIcons.Trash, stringResource(removeWord(row.inTrash)), scheme.errorContainer, scheme.error, asks = row.inTrash,
        ) { model.remove(setOf(row.id), row.inTrash) }
        // The row stays: it only changes its look, so it comes straight back.
        SwipeAction.MARK_READ -> Swipe(
            PrudiiIcons.Mail, stringResource(readWord(row.read)), scheme.secondaryContainer, scheme.onSecondaryContainer, asks = true,
        ) { model.markRead(listOf(row), !row.read); null }
        SwipeAction.NOTHING -> null
    }
}

private fun Swipe.spoken() = CustomAccessibilityAction(label) { act().let { true } }

internal fun removeWord(inTrash: Boolean) = if (inTrash) R.string.delete_forever else R.string.delete
internal fun starWord(starred: Boolean) = if (starred) R.string.unstar else R.string.star
internal fun readWord(read: Boolean) = if (read) R.string.mark_unread else R.string.mark_read
