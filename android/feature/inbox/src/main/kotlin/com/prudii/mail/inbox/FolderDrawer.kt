package com.prudii.mail.inbox

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.ReorderState
import com.prudii.mail.ui.SyncChip
import com.prudii.mail.ui.SyncLine
import com.prudii.mail.ui.SyncTrouble
import com.prudii.mail.ui.WholeWords
import com.prudii.mail.ui.initials
import com.prudii.mail.ui.rememberReorder
import com.prudii.mail.ui.rememberSyncLine
import com.prudii.mail.ui.syncTrace

private const val APP_NAME = "Prudii Mail"

/** The foot of the menu while it is arranged. */
private const val FOOT_PALE = .35f

/** Of an entry of the menu, and of the mark behind the chosen one. */
internal val EntryShape = RoundedCornerShape(12.dp)

internal class MenuActions(
    val choose: (String?) -> Unit,
    val open: (MailScope) -> Unit,
    val openAccounts: () -> Unit,
    val openOutbox: () -> Unit = {},
    val openDrafts: () -> Unit = {},
    val openSettings: () -> Unit = {},
    /** The folders shown, in their new order; the others keep their places. */
    val orderFolders: (List<FolderRole>) -> Unit = {},
    val orderOwnFolders: (accountId: String, paths: List<String>) -> Unit = { _, _ -> },
    val orderAccounts: (List<String>) -> Unit = {},
    val resetOrder: () -> Unit = {},
)

/** What all entries of the menu share. */
private class Lines(
    val scope: MailScope?,
    val actions: MenuActions,
    val mark: MovingMark,
    val entries: EntriesMotion?,
    val arranging: Arranging,
    /** The handles come and go with it. */
    val turn: Transition<Boolean>,
    /** 1 while the menu is used as usual, 0 while it is arranged. */
    val usual: State<Float>,
) {
    /** What a touch looks like. Nothing while arranging: a ripple begun by holding would stay in the lifted entry. */
    @Composable
    fun touch(): Indication? = LocalIndication.current.takeUnless { arranging.on }
}

/** Accounts on top, their folders below. Fills the drawer and the unfolded rail; [navigation] is the start of the title line. [entries]: they come in with the drawer. Holding an entry starts [arranging]. */
@Composable
internal fun FolderList(
    menu: FolderMenu,
    scope: MailScope?,
    time: MailTime?,
    actions: MenuActions,
    modifier: Modifier = Modifier,
    entries: EntriesMotion? = null,
    arranging: Arranging = remember { Arranging() },
    navigation: (@Composable () -> Unit)? = null,
) = Column(modifier) {
    val turn = updateTransition(arranging.on, "arranging")
    val usual = turn.usualPart()
    val mark = rememberMovingMark(scope)
    val sync = rememberSyncLine(menu.accounts.associate { it.id to it.run })
    val lines = Lines(scope, actions, mark, entries, arranging, turn, usual)
    val list = rememberLazyListState()
    // The circles on top follow the account under the finger.
    val accounts = rememberReorder(menu.accounts, MenuAccount::id, list) { actions.orderAccounts(it.map(MenuAccount::id)) }
    // Later than all others, so it is asked first.
    if (arranging.on) BackHandler { arranging.on = false }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = if (navigation == null) 20.dp else 6.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        navigation?.invoke()
        ArrangeTitle(APP_NAME, arranging, sync)
    }
    LazyColumn(Modifier.weight(1f).markGround(mark, MaterialTheme.colorScheme.primaryContainer, EntryShape, alpha = usual), list) {
        // Counted from top to bottom, also what is no folder, so that all come in one after the other.
        var next = 0
        fun folders(folders: List<MenuFolder>) {
            val first = next
            next += folders.size
            itemsIndexed(folders, { _, folder -> "folder-${folder.scope.saved()}" }, { _, _ -> "folder" }) { index, folder ->
                FolderLine(folder, first + index, lines, null, Modifier.padding(horizontal = 8.dp))
            }
        }
        // One item for all: the places of its entries must not depend on what the list has scrolled.
        fun sortable(key: String, folders: List<MenuFolder>, onOrder: (List<MenuFolder>) -> Unit) {
            if (folders.isEmpty()) return
            val first = next
            next += folders.size
            item("$key-${menu.chosen?.id}", key) { SortableFolders(folders, first, lines, list, onOrder) }
        }
        fun entry(key: String, type: String, content: @Composable (Modifier) -> Unit) {
            val index = next++
            item(key, type) { content(Modifier.comesInWith(entries, index)) }
        }
        folders(menu.top)
        if (menu.accounts.size > 1) entry("accounts", "accounts") { comes ->
            Row(
                comes.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                Arrangement.spacedBy(2.dp),
            ) {
                AccountTile(null, menu.chosen == null, 46.dp, !arranging.on) { actions.choose(null) }
                val order = accounts.items.map(MenuAccount::id)
                for (account in accounts.items) key(account.id) {
                    AccountTile(account, menu.chosen == account, 46.dp, !arranging.on, Modifier.glidesToPlace(order)) { actions.choose(account.id) }
                }
            }
        }
        menu.chosen?.let { account -> entry("chosen", "chosen") { AccountLine(account, time, sync, it.padding(horizontal = 20.dp)) } }
        val (own, known) = menu.folders.partition { it.role == FolderRole.CUSTOM }
        val (fixed, onTop) = known.partition { it.role in DEFAULT_FOLDER_ORDER }
        folders(onTop)
        sortable("fixed", fixed) { shown -> actions.orderFolders(shown.map(MenuFolder::role)) }
        if (menu.outbox > 0) entry("outbox", "folder") {
            BoxLine(PrudiiIcons.Sent, stringResource(R.string.outbox_item, menu.outbox), it, !arranging.on, actions.openOutbox)
        }
        if (menu.drafts > 0) entry("drafts", "folder") {
            BoxLine(PrudiiIcons.Drafts, stringResource(R.string.drafts_item, menu.drafts), it, !arranging.on, actions.openDrafts)
        }
        if (own.isNotEmpty()) {
            entry("folders", "section") { Section(stringResource(R.string.section_folders), it) }
            sortable("own", own) { shown -> menu.chosen?.let { actions.orderOwnFolders(it.id, shown.map(MenuFolder::path)) } }
        }
        if (menu.inboxOnly) entry("inbox-only", "hint") {
            Text(
                stringResource(R.string.pop3_inbox_only),
                it.padding(horizontal = 20.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (menu.chosen == null && menu.accounts.isNotEmpty()) {
            entry("section", "section") { Section(stringResource(R.string.section_accounts), it) }
            val first = next
            item("account-list", "account-list") {
                Column(Modifier.padding(horizontal = 8.dp)) {
                    accounts.items.forEachIndexed { index, account ->
                        key(account.id) { AccountEntry(account, time, first + index, lines, sync, accounts.takeIf { it.items.size > 1 }) }
                    }
                }
            }
        }
    }
    // Outside of the list, so that it is seen without scrolling.
    ResetOrder(arranging.on && menu.arranged, actions.resetOrder)
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        Modifier.graphicsLayer { alpha = lerp(FOOT_PALE, 1f, usual.value) }.padding(horizontal = 8.dp, vertical = 4.dp).fillMaxWidth(),
        Arrangement.spacedBy(4.dp),
    ) {
        FooterEntry(PrudiiIcons.Mail, stringResource(R.string.open_accounts), !arranging.on, actions.openAccounts, Modifier.weight(1f))
        FooterEntry(PrudiiIcons.Settings, stringResource(R.string.open_settings), !arranging.on, actions.openSettings, Modifier.weight(1f))
    }
}

/** An entry at the foot of the drawer: icon above, text below, at least 48 dp high. */
@Composable
private fun FooterEntry(@DrawableRes icon: Int, text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.Center,
        Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        val style = MaterialTheme.typography.labelMedium
        Text(text, style = style, textAlign = TextAlign.Center, autoSize = WholeWords(style.fontSize))
    }
}

@Composable
private fun SortableFolders(folders: List<MenuFolder>, first: Int, lines: Lines, list: LazyListState, onOrder: (List<MenuFolder>) -> Unit) {
    val order = rememberReorder(folders, MenuFolder::scope, list, onOrder)
    Column(Modifier.padding(horizontal = 8.dp)) {
        order.items.forEachIndexed { index, folder ->
            key(folder.scope) { FolderLine(folder, first + index, lines, order.takeIf { it.items.size > 1 }) }
        }
    }
}

/** A page of its own, not a folder: the outbox and the drafts of this device, for all accounts. */
@Composable
private fun BoxLine(@DrawableRes icon: Int, title: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(EntryShape)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = title }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, tint = scheme.onSurfaceVariant)
        Text(title, Modifier.weight(1f), color = scheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun Section(title: String, modifier: Modifier) = Column(modifier.padding(horizontal = 16.dp)) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        title,
        Modifier.padding(horizontal = 4.dp, vertical = 4.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.labelSmall,
    )
}

/** The coloured circle of an account with its name; null means all accounts. */
@Composable
internal fun AccountTile(
    account: MenuAccount?,
    selected: Boolean,
    size: Dp,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val spoken = account?.name ?: stringResource(R.string.all_accounts)
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).selectable(selected, enabled, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = spoken }
            .widthIn(min = 64.dp, max = 80.dp).padding(vertical = 4.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterHorizontally,
    ) {
        val shape = if (selected) RoundedCornerShape(16.dp) else CircleShape
        Box(
            Modifier.border(2.5.dp, if (selected) scheme.primary else Color.Transparent, RoundedCornerShape(20.dp)).padding(4.5.dp)
                .size(size).background(account?.let { Color(it.color) } ?: scheme.outlineVariant, shape),
            Alignment.Center,
        ) {
            if (account == null) Icon(painterResource(PrudiiIcons.Inbox), null, tint = scheme.onSurface)
            else Text(
                initials(account.name, "").take(2).ifBlank { "?" },
                Modifier.clearAndSetSemantics {},
                color = Color.White,
                fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() },
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            account?.name ?: stringResource(R.string.filter_all),
            Modifier.clearAndSetSemantics {}.padding(horizontal = 2.dp),
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.Bold else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
        )
    }
}

/** The account whose folders are shown. */
@Composable
private fun AccountLine(account: MenuAccount, time: MailTime?, sync: SyncLine, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().syncTrace(sync, account.id, Color(account.color), 0.dp, 0.dp).heightIn(min = 52.dp).padding(vertical = 6.dp)
        .semantics(mergeDescendants = true) {},
    verticalAlignment = Alignment.CenterVertically,
) {
    AccountText(account, time, FontWeight.Bold, null, Modifier.weight(1f))
    SyncMark(account, sync)
}

/** How the last fetch ended: trouble stays until the next one, "+3" or the tick goes by itself. */
@Composable
private fun SyncMark(account: MenuAccount, sync: SyncLine) {
    val place = Modifier.padding(start = 10.dp)
    if (account.failing && !account.run.running) SyncTrouble(stringResource(R.string.account_failing), place)
    else SyncChip(sync, account.id, Color(account.color), place)
}

/** One of several accounts, with its colour and its unread mails. [order]: the group it can be arranged in. */
@Composable
private fun AccountEntry(account: MenuAccount, time: MailTime?, index: Int, lines: Lines, sync: SyncLine, order: ReorderState<MenuAccount>?) = Row(
    Modifier.fillMaxWidth().arrangeItem(order, account.id).comesInWith(lines.entries, index)
        .arrangeOnHold(order, account.id, lines.arranging).clip(EntryShape)
        .clickable(null, lines.touch(), !lines.arranging.on) { lines.actions.choose(account.id) }
        // Starts under the name.
        .syncTrace(sync, account.id, Color(account.color), 38.dp, 16.dp)
        .heightIn(min = 52.dp).padding(start = 12.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(12.dp).background(Color(account.color), CircleShape))
    AccountText(account, time, null, lines.turn, Modifier.weight(1f).padding(start = 14.dp, top = 6.dp, bottom = 6.dp))
    SyncMark(account, sync)
    ArrangeEnd(order, account.id, account.name, lines.arranging, lines.turn, lines.usual) {
        if (account.unread > 0) {
            val spoken = pluralStringResource(R.plurals.unread_count, account.unread, account.unread)
            Text(
                "${account.unread}",
                Modifier.padding(start = 14.dp, end = 8.dp).semantics { contentDescription = spoken },
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun AccountText(account: MenuAccount, time: MailTime?, weight: FontWeight?, turn: Transition<Boolean>?, modifier: Modifier = Modifier) = Column(modifier) {
    val name = rememberTextLines(turn)
    val status = rememberTextLines(turn)
    Text(
        account.name,
        fontWeight = weight,
        maxLines = name.atMost(),
        overflow = TextOverflow.Ellipsis,
        onTextLayout = name::see,
        style = MaterialTheme.typography.titleSmall,
    )
    Text(
        account.statusText(time),
        maxLines = status.atMost(),
        overflow = TextOverflow.Ellipsis,
        onTextLayout = status::see,
        color = if (account.status == AccountStatus.LOGIN) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun MenuAccount.statusText(time: MailTime?) = when (status) {
    AccountStatus.LOGIN -> stringResource(R.string.account_login)
    AccountStatus.RUNNING -> stringResource(R.string.sync_running)
    AccountStatus.SYNCED -> if (syncedAt == null || time == null) stringResource(R.string.empty_unfetched)
    else stringResource(R.string.account_synced, time.moment(syncedAt))
}

/** [order]: the group it can be arranged in. */
@Composable
private fun FolderLine(folder: MenuFolder, index: Int, lines: Lines, order: ReorderState<MenuFolder>?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val selected = folder.scope == lines.scope
    // While arranging nothing is marked, only places count.
    val marked = selected && !lines.arranging.on
    val color = if (marked) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val title = folder.title()
    val spoken = if (lines.arranging.on) title else folder.spoken()
    val height = rememberTextLines(lines.turn)
    Row(
        // The mark is measured where the entry ends up, and shifts itself.
        modifier.fillMaxWidth().markPlace(lines.mark, selected, lines.entries, index).arrangeItem(order, folder.scope)
            .comesInWith(lines.entries, index).arrangeOnHold(order, folder.scope, lines.arranging).clip(EntryShape)
            .selectable(selected, null, lines.touch(), !lines.arranging.on) { lines.actions.open(folder.scope) }
            .semantics { contentDescription = spoken }
            .heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(folder.icon), null, tint = color)
        Text(
            title,
            Modifier.weight(1f).padding(start = 14.dp, top = 6.dp, bottom = 6.dp),
            color = if (marked) color else scheme.onSurface,
            fontWeight = if (marked) FontWeight.Bold else null,
            maxLines = height.atMost(3),
            overflow = TextOverflow.Ellipsis,
            onTextLayout = height::see,
            style = MaterialTheme.typography.titleSmall,
        )
        ArrangeEnd(order, folder.scope, title, lines.arranging, lines.turn, lines.usual) {
            if (folder.unread > 0) UnreadPill(folder, selected, Modifier.padding(start = 14.dp, end = 8.dp))
        }
    }
}

/** Spam is quiet: nobody has to look there. */
@Composable
internal fun UnreadPill(folder: MenuFolder, selected: Boolean, modifier: Modifier = Modifier, small: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val (back, front) = when {
        selected -> scheme.primary to scheme.onPrimary
        folder.role == FolderRole.SPAM -> scheme.outlineVariant to scheme.onSurface
        else -> scheme.primaryContainer to scheme.onPrimaryContainer
    }
    Box(
        modifier.background(back, RoundedCornerShape(20.dp)).widthIn(min = if (small) 18.dp else 24.dp)
            .padding(horizontal = if (small) 5.dp else 7.dp, vertical = if (small) 1.dp else 2.dp),
        Alignment.Center,
    ) {
        Text(
            if (small && folder.unread > 99) "99+" else "${folder.unread}",
            Modifier.clearAndSetSemantics {},
            color = front,
            fontSize = if (small) 11.5.sp else 12.5.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 16.sp,
            maxLines = 1,
        )
    }
}

@Composable
internal fun MenuFolder.spoken(): String =
    if (unread == 0) title() else "${title()}, ${pluralStringResource(R.plurals.unread_count, unread, unread)}"

@Composable
private fun MenuFolder.title(): String = when {
    !merged -> role.word() ?: name
    role == FolderRole.INBOX -> stringResource(R.string.all_inboxes)
    role == FolderRole.SENT -> stringResource(R.string.all_sent)
    role == FolderRole.DRAFTS -> stringResource(R.string.all_drafts)
    role == FolderRole.ARCHIVE -> stringResource(R.string.all_archive)
    role == FolderRole.SPAM -> stringResource(R.string.all_spam)
    role == FolderRole.TRASH -> stringResource(R.string.all_trash)
    else -> role.word().orEmpty()
}

@get:DrawableRes
internal val MenuFolder.icon: Int
    get() = when (role) {
        FolderRole.INBOX -> PrudiiIcons.Inbox
        FolderRole.SENT -> PrudiiIcons.Sent
        FolderRole.DRAFTS -> PrudiiIcons.Drafts
        FolderRole.ARCHIVE -> PrudiiIcons.Archive
        FolderRole.SPAM -> PrudiiIcons.Spam
        FolderRole.TRASH -> PrudiiIcons.Trash
        FolderRole.STARRED -> PrudiiIcons.Star
        FolderRole.ALL -> PrudiiIcons.Mail
        FolderRole.IMPORTANT, FolderRole.CUSTOM -> PrudiiIcons.Folder
    }
