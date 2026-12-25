package com.prudii.mail.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiIcons

/** Accounts and folders as icons; the menu button unfolds it to the names, where the user's own folders are too. */
@Composable
internal fun FolderRail(
    menu: FolderMenu,
    scope: MailScope?,
    time: MailTime?,
    actions: MenuActions,
    modifier: Modifier = Modifier,
    onCompose: (() -> Unit)? = null,
) {
    var unfolded by rememberSaveable { mutableStateOf(false) }
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxHeight(), color = scheme.surfaceContainer, contentColor = scheme.onSurface) {
        Box(Modifier.windowInsetsPadding(sides)) {
            // Large text needs more room, or words break.
            val width = if (LocalDensity.current.fontScale > 1.3f) 320.dp else 272.dp
            if (unfolded) FolderList(menu, scope, time, actions, Modifier.width(width)) { MenuButton(unfolded = true) { unfolded = false } }
            else Icons(menu, scope, actions, onCompose) { unfolded = true }
        }
    }
}

/** [unfolded] is told by TalkBack; null if the button opens something else. */
@Composable
internal fun MenuButton(unfolded: Boolean? = null, onClick: () -> Unit) = IconButton(
    onClick,
    Modifier.semantics {
        if (unfolded == true) collapse { onClick(); true }
        if (unfolded == false) expand { onClick(); true }
    },
) {
    Icon(painterResource(PrudiiIcons.Menu), stringResource(R.string.menu), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Icons(menu: FolderMenu, scope: MailScope?, actions: MenuActions, onCompose: (() -> Unit)?, onUnfold: () -> Unit) {
    val mark = rememberMovingMark(scope)
    Column(Modifier.width(88.dp).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        MenuButton(unfolded = false, onUnfold)
        if (onCompose != null) {
            ComposeButton(labelled = { false }, onCompose, Modifier.padding(top = 8.dp).testTag("compose-rail"))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).markGround(mark, MaterialTheme.colorScheme.primaryContainer, EntryShape)
                .padding(vertical = 8.dp),
            Arrangement.spacedBy(4.dp),
            Alignment.CenterHorizontally,
        ) {
            for (folder in menu.top) FolderIcon(folder, folder.scope == scope, mark) { actions.open(folder.scope) }
            if (menu.accounts.size > 1) {
                AccountTile(null, menu.chosen == null, 40.dp) { actions.choose(null) }
                val order = menu.accounts.map(MenuAccount::id)
                for (account in menu.accounts) key(account.id) {
                    AccountTile(account, menu.chosen == account, 40.dp, modifier = Modifier.glidesToPlace(order)) { actions.choose(account.id) }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp).width(40.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            for (folder in menu.folders) {
                if (folder.role != FolderRole.CUSTOM) FolderIcon(folder, folder.scope == scope, mark) { actions.open(folder.scope) }
            }
            if (menu.outbox > 0) BoxIcon(PrudiiIcons.Sent, stringResource(R.string.outbox_item, menu.outbox), menu.outbox, actions.openOutbox)
            if (menu.drafts > 0) BoxIcon(PrudiiIcons.Drafts, stringResource(R.string.drafts_item, menu.drafts), menu.drafts, actions.openDrafts)
        }
        IconButton(actions.openAccounts) {
            Icon(
                painterResource(PrudiiIcons.Mail),
                stringResource(R.string.open_accounts),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(actions.openSettings) {
            Icon(
                painterResource(PrudiiIcons.Settings),
                stringResource(R.string.open_settings),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BoxIcon(@DrawableRes icon: Int, spoken: String, count: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken },
        Alignment.Center,
    ) {
        Icon(painterResource(icon), null, tint = scheme.onSurfaceVariant)
        Box(
            Modifier.align(Alignment.TopEnd).padding(2.dp).background(scheme.primaryContainer, RoundedCornerShape(20.dp))
                .widthIn(min = 18.dp).padding(horizontal = 5.dp),
            Alignment.Center,
        ) {
            Text(
                if (count > 99) "99+" else "$count", Modifier.clearAndSetSemantics {},
                color = scheme.onPrimaryContainer, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
        }
    }
}

@Composable
private fun FolderIcon(folder: MenuFolder, selected: Boolean, mark: MovingMark, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spoken = folder.spoken()
    Box(
        Modifier.markPlace(mark, selected).size(56.dp, 48.dp).clip(EntryShape)
            .selectable(selected, onClick = onClick)
            .semantics { contentDescription = spoken },
        Alignment.Center,
    ) {
        Icon(painterResource(folder.icon), null, tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
        if (folder.unread > 0) UnreadPill(folder, selected, Modifier.align(Alignment.TopEnd).padding(2.dp), small = true)
    }
}
