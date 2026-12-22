package com.prudii.mail.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.PrudiiIcons

/** Stands in for the title line while mails are selected. */
@Composable
internal fun SelectionBar(state: InboxState, model: InboxViewModel) {
    val picked = state.picked
    val inTrash = picked.isNotEmpty() && picked.all { it.inTrash }
    val starred = picked.isNotEmpty() && picked.all { it.starred }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarButton(PrudiiIcons.Close, stringResource(R.string.clear_selection), model::clearSelection)
        Text(
            pluralStringResource(R.plurals.selected_count, state.selection.size, state.selection.size),
            Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 6.dp).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleLarge,
        )
        if (picked.any { it.canArchive }) BarButton(PrudiiIcons.Archive, stringResource(R.string.archive)) { model.archive(state.selection) }
        BarButton(PrudiiIcons.Trash, stringResource(removeWord(inTrash))) { model.remove(state.selection, inTrash) }
        MoreMenu(
            listOf(
                MenuEntry(PrudiiIcons.Mail, stringResource(R.string.mark_read)) { model.markRead(picked, true) },
                MenuEntry(PrudiiIcons.Mail, stringResource(R.string.mark_unread)) { model.markRead(picked, false) },
                MenuEntry(PrudiiIcons.Star, stringResource(starWord(starred))) { model.star(picked, !starred) },
                MenuEntry(PrudiiIcons.Close, stringResource(R.string.clear_selection), model::clearSelection),
            ),
        )
    }
}

@Composable
internal fun BarButton(icon: Int, label: String, onClick: () -> Unit) = IconButton(onClick) {
    Icon(painterResource(icon), label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal class MenuEntry(val icon: Int, val label: String, val onClick: () -> Unit)

@Composable
internal fun MoreMenu(entries: List<MenuEntry>) = Box {
    var open by remember { mutableStateOf(false) }
    BarButton(PrudiiIcons.More, stringResource(R.string.more)) { open = true }
    DropdownMenu(
        open,
        { open = false },
        Modifier.widthIn(min = 254.dp),
        shape = RoundedCornerShape(16.dp),
        containerColor = if (isSystemInDarkTheme()) Color(0xFF29292D) else MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        for (entry in entries) DropdownMenuItem(
            text = { Text(entry.label, style = MaterialTheme.typography.bodyMedium) },
            onClick = {
                open = false
                entry.onClick()
            },
            leadingIcon = { Icon(painterResource(entry.icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        )
    }
}
