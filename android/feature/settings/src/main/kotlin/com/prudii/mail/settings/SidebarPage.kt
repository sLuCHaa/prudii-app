package com.prudii.mail.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.ReorderLabels
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.Unfold
import com.prudii.mail.ui.rememberReorder
import com.prudii.mail.ui.reorderHandle
import com.prudii.mail.ui.reorderItem
import com.prudii.mail.ui.reorderLongPress

@Composable
fun SidebarRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val state by model.sidebar.collectAsStateWithLifecycle()
    val known = state
    if (known == null) Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    else SidebarPage(known, onBack, model::setFolderOrder, model::setAccountOrder, model::setOwnFolders, model::resetSidebar, modifier)
}

/** The order of the sidebar: the fixed folders, the accounts and the own folders of each account. */
@Composable
internal fun SidebarPage(
    sidebar: SidebarUi,
    onBack: (() -> Unit)?,
    onFolderOrder: (List<FolderRole>) -> Unit,
    onAccountOrder: (List<String>) -> Unit,
    onOwnFolders: (accountId: String, paths: List<String>) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    SettingsPane(stringResource(R.string.sidebar_title), onBack, stringResource(R.string.settings_back), modifier, scroll = scroll) {
        Hint(stringResource(R.string.sidebar_hint), Modifier.padding(bottom = 4.dp))
        SectionLabel(stringResource(R.string.sidebar_folders))
        SortCard(sidebar.folders, { it }, scroll, onFolderOrder) { role ->
            Entry(
                stringResource(folderName(role)),
                if (role == FolderRole.IMPORTANT || role == FolderRole.ALL) stringResource(R.string.sidebar_only_some) else null,
            ) { Icon(painterResource(folderIcon(role)), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Hint(stringResource(R.string.sidebar_folders_hint))
        if (sidebar.accounts.size > 1) {
            SectionLabel(stringResource(R.string.import_accounts))
            SortCard(sidebar.accounts, { it.id }, scroll, { list -> onAccountOrder(list.map { it.id }) }) { account ->
                Entry(account.title) { Dot(Color(account.color)) }
            }
            Hint(stringResource(R.string.sidebar_accounts_hint))
        }
        for (account in sidebar.accounts) {
            if (account.folders.size < 2) continue
            key(account.id) {
                SectionLabel(stringResource(R.string.sidebar_own_folders, account.title))
                SortCard(account.folders, { it.path }, scroll, { list -> onOwnFolders(account.id, list.map { it.path }) }) { folder ->
                    Entry(folder.name) {
                        Icon(painterResource(PrudiiIcons.Folder), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Unfold(sidebar.changed) {
            QuietButton(
                stringResource(R.string.sidebar_reset), onReset, Modifier.fillMaxWidth().padding(top = 22.dp), icon = PrudiiIcons.Reset,
            )
        }
    }
}

/** What an entry of a card shows. */
private class Entry(val name: String, val text: String? = null, val lead: @Composable () -> Unit)

/**
 * A card whose entries are one group to order. No lines between them: they would lie over the lifted entry; the edge of 4 dp
 * gives it room to grow.
 */
@Composable
private fun <T : Any> SortCard(
    items: List<T>,
    keyOf: (T) -> Any,
    scroll: ScrollState,
    onDone: (List<T>) -> Unit,
    entry: @Composable (T) -> Entry,
) {
    val up = stringResource(R.string.sidebar_move_up)
    val down = stringResource(R.string.sidebar_move_down)
    val place = stringResource(R.string.sidebar_place)
    val state = rememberReorder(items, keyOf, scroll, onDone)
    PrudiiCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(4.dp)) {
            for (item in state.items) key(keyOf(item)) {
                val id = keyOf(item)
                val shown = entry(item)
                val labels = ReorderLabels(stringResource(R.string.sidebar_move, shown.name), up, down) { at, of -> place.format(at, of) }
                Row(
                    Modifier.reorderItem(state, id).reorderLongPress(state, id) {}.fillMaxWidth().heightIn(min = 52.dp)
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(Modifier.size(24.dp), Alignment.Center) { shown.lead() }
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(shown.name, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.5.sp, lineHeight = 21.sp), fontWeight = FontWeight.Medium)
                        if (shown.text != null) Text(
                            shown.text, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, lineHeight = 19.sp),
                        )
                    }
                    Box(Modifier.size(48.dp).reorderHandle(state, id, labels), Alignment.Center) {
                        Icon(painterResource(PrudiiIcons.Grip), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}

@Composable
private fun Dot(color: Color) = Box(Modifier.size(12.dp).background(color, CircleShape))

private fun folderName(role: FolderRole): Int = when (role) {
    FolderRole.SENT -> R.string.sidebar_folder_sent
    FolderRole.DRAFTS -> R.string.sidebar_folder_drafts
    FolderRole.ARCHIVE -> R.string.sidebar_folder_archive
    FolderRole.SPAM -> R.string.sidebar_folder_spam
    FolderRole.TRASH -> R.string.sidebar_folder_trash
    FolderRole.IMPORTANT -> R.string.sidebar_folder_important
    // Only the sortable roles come here.
    else -> R.string.sidebar_folder_all
}

private fun folderIcon(role: FolderRole): Int = when (role) {
    FolderRole.SENT -> PrudiiIcons.Sent
    FolderRole.DRAFTS -> PrudiiIcons.Drafts
    FolderRole.ARCHIVE -> PrudiiIcons.Archive
    FolderRole.SPAM -> PrudiiIcons.Spam
    FolderRole.TRASH -> PrudiiIcons.Trash
    FolderRole.ALL -> PrudiiIcons.Mail
    else -> PrudiiIcons.Folder
}
