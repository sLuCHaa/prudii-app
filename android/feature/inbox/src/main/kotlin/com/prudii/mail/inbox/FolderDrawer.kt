package com.prudii.mail.inbox

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.initials

private const val APP_NAME = "Prudii Mail"

internal class MenuActions(
    val choose: (String?) -> Unit,
    val open: (MailScope) -> Unit,
    val openAccounts: () -> Unit,
    val openOutbox: () -> Unit = {},
    val openDrafts: () -> Unit = {},
    val openSettings: () -> Unit = {},
)

/** Accounts on top, their folders below. Fills the drawer and the unfolded rail; [navigation] is the start of the title line. */
@Composable
internal fun FolderList(
    menu: FolderMenu,
    scope: MailScope?,
    time: MailTime?,
    actions: MenuActions,
    modifier: Modifier = Modifier,
    navigation: (@Composable () -> Unit)? = null,
) = Column(modifier) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = if (navigation == null) 20.dp else 6.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        navigation?.invoke()
        Text(APP_NAME, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
    LazyColumn(Modifier.weight(1f)) {
        folders(menu.top, scope, actions)
        if (menu.accounts.size > 1) item("accounts", "accounts") {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                Arrangement.spacedBy(2.dp),
            ) {
                AccountTile(null, menu.chosen == null, 46.dp) { actions.choose(null) }
                for (account in menu.accounts) AccountTile(account, menu.chosen == account, 46.dp) { actions.choose(account.id) }
            }
        }
        menu.chosen?.let { account -> item("chosen", "chosen") { AccountLine(account, time, Modifier.padding(horizontal = 20.dp)) } }
        val (own, usual) = menu.folders.partition { it.role == FolderRole.CUSTOM }
        folders(usual, scope, actions)
        if (menu.outbox > 0) item("outbox", "folder") {
            BoxLine(PrudiiIcons.Sent, stringResource(R.string.outbox_item, menu.outbox), actions.openOutbox)
        }
        if (menu.drafts > 0) item("drafts", "folder") {
            BoxLine(PrudiiIcons.Drafts, stringResource(R.string.drafts_item, menu.drafts), actions.openDrafts)
        }
        if (own.isNotEmpty()) {
            item("folders", "section") { Section(stringResource(R.string.section_folders)) }
            folders(own, scope, actions)
        }
        if (menu.inboxOnly) item("inbox-only", "hint") {
            Text(
                stringResource(R.string.pop3_inbox_only),
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (menu.chosen == null && menu.accounts.isNotEmpty()) {
            item("section", "section") { Section(stringResource(R.string.section_accounts)) }
            items(menu.accounts, { "account-${it.id}" }, { "account" }) { account ->
                AccountLine(
                    account, time,
                    Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(12.dp)).clickable { actions.choose(account.id) }
                        .padding(horizontal = 12.dp),
                    summary = true,
                )
            }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp).fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        FooterEntry(PrudiiIcons.Mail, stringResource(R.string.open_accounts), actions.openAccounts, Modifier.weight(1f))
        FooterEntry(PrudiiIcons.Settings, stringResource(R.string.open_settings), actions.openSettings, Modifier.weight(1f))
    }
}

/** An entry at the foot of the drawer: icon above, text below, at least 48 dp high. */
@Composable
private fun FooterEntry(@DrawableRes icon: Int, text: String, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.Center,
        Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

private fun LazyListScope.folders(folders: List<MenuFolder>, scope: MailScope?, actions: MenuActions) =
    items(folders, { "folder-${it.scope.saved()}" }, { "folder" }) { FolderLine(it, it.scope == scope) { actions.open(it.scope) } }

/** A page of its own, not a folder: the outbox and the drafts of this device, for all accounts. */
@Composable
private fun BoxLine(@DrawableRes icon: Int, title: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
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
private fun Section(title: String) = Column(Modifier.padding(horizontal = 16.dp)) {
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
internal fun AccountTile(account: MenuAccount?, selected: Boolean, size: Dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spoken = account?.name ?: stringResource(R.string.all_accounts)
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).selectable(selected, role = Role.Tab, onClick = onClick)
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

/** Name and state of an account. [summary]: one of several, with its colour and its unread mails. */
@Composable
private fun AccountLine(account: MenuAccount, time: MailTime?, modifier: Modifier = Modifier, summary: Boolean = false) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 6.dp).semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        if (summary) Box(Modifier.size(12.dp).background(Color(account.color), CircleShape))
        Column(Modifier.weight(1f)) {
            Text(account.name, fontWeight = if (summary) null else FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            Text(
                account.statusText(time),
                color = if (account.status == AccountStatus.LOGIN) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (summary && account.unread > 0) {
            val spoken = pluralStringResource(R.plurals.unread_count, account.unread, account.unread)
            Text(
                "${account.unread}",
                Modifier.semantics { contentDescription = spoken },
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun MenuAccount.statusText(time: MailTime?) = when (status) {
    AccountStatus.LOGIN -> stringResource(R.string.account_login)
    AccountStatus.RUNNING -> stringResource(R.string.sync_running)
    AccountStatus.SYNCED -> if (syncedAt == null || time == null) stringResource(R.string.empty_unfetched)
    else stringResource(R.string.account_synced, time.moment(syncedAt))
}

@Composable
private fun FolderLine(folder: MenuFolder, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val spoken = folder.spoken()
    Row(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .selectable(selected, onClick = onClick)
            .semantics { contentDescription = spoken }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Icon(painterResource(folder.icon), null, tint = color)
        Text(
            folder.title(),
            Modifier.weight(1f),
            color = if (selected) color else scheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else null,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
        if (folder.unread > 0) UnreadPill(folder, selected)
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
