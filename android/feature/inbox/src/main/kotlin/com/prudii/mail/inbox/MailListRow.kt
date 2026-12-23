package com.prudii.mail.inbox

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
    val scheme = MaterialTheme.colorScheme
    val archive = if (selecting || !row.canArchive) null else Swipe(
        PrudiiIcons.Archive, stringResource(R.string.archive), scheme.primaryContainer, scheme.onPrimaryContainer,
    ) { model.archive(setOf(row.id)) }
    val remove = if (selecting) null else Swipe(
        PrudiiIcons.Trash, stringResource(removeWord(row.inTrash)), scheme.errorContainer, scheme.error, asks = row.inTrash,
    ) { model.remove(setOf(row.id), row.inTrash) }
    val star = stringResource(starWord(row.starred))
    val read = stringResource(readWord(row.read))
    val spoken = if (selecting) emptyList() else listOfNotNull(
        archive?.spoken(),
        remove?.spoken(),
        CustomAccessibilityAction(star) { model.star(listOf(row), !row.starred); true },
        CustomAccessibilityAction(read) { model.markRead(listOf(row), !row.read); true },
    )
    SwipeRow(archive, remove, model.undone) {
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

private fun Swipe.spoken() = CustomAccessibilityAction(label) { act().let { true } }

internal fun removeWord(inTrash: Boolean) = if (inTrash) R.string.delete_forever else R.string.delete
internal fun starWord(starred: Boolean) = if (starred) R.string.unstar else R.string.star
internal fun readWord(read: Boolean) = if (read) R.string.mark_unread else R.string.mark_read
