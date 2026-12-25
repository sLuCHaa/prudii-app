package com.prudii.mail.inbox

import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.orderedBy
import com.prudii.mail.ui.SyncRun

/** The accounts and folders to choose from, in the drawer and in the rail. */
data class FolderMenu(
    val accounts: List<MenuAccount>,
    /** The account whose folders are shown; null for all of them. */
    val chosen: MenuAccount?,
    val folders: List<MenuFolder>,
    /** The account shown is a POP3 account, which downloads the inbox only. */
    val inboxOnly: Boolean = false,
    /** Mails in the outbox and drafts on this device, for all accounts; shown only if not 0. */
    val outbox: Int = 0,
    val drafts: Int = 0,
    /** With two accounts or more: all inboxes and the starred mails, above the accounts, whichever account is chosen. Else empty. */
    val top: List<MenuFolder> = emptyList(),
    /** The person here has arranged folders or accounts. */
    val arranged: Boolean = false,
)

data class MenuAccount(
    val id: String,
    val name: String,
    val color: Int,
    /** Unread mails in the inbox. */
    val unread: Int,
    val syncedAt: Long?,
    val status: AccountStatus,
    val run: SyncRun = SyncRun(),
    /** The last fetch went wrong for another reason than the login. */
    val failing: Boolean = false,
)

enum class AccountStatus { SYNCED, RUNNING, LOGIN }

data class MenuFolder(
    val scope: MailScope,
    val role: FolderRole,
    /** The server's name; shown only if [role] is CUSTOM. */
    val name: String,
    /** Spans several accounts. */
    val merged: Boolean,
    val unread: Int,
    /** Where the server has it; empty if it is not one folder. */
    val path: String = "",
)

internal fun folderMenu(accounts: List<AccountEntity>, folders: List<FolderRow>, app: HostState, chosen: String?, counts: Counts = Counts()): FolderMenu {
    val entries = accounts.map { account ->
        val inbox = folders.find { it.accountId == account.id && it.role == FolderRole.INBOX }
        MenuAccount(
            account.id, account.name, account.color, inbox?.unread ?: 0, inbox?.syncedAt,
            when (account.id) {
                in app.needsLogin -> AccountStatus.LOGIN
                in app.fetching -> AccountStatus.RUNNING
                else -> AccountStatus.SYNCED
            },
            app.run(account.id),
            account.id in app.failing,
        )
    }
    val only = entries.singleOrNull()
    val account = only ?: entries.find { it.id == chosen }
    val top = if (entries.size < 2) emptyList() else listOf(
        MenuFolder(MailScope.AllOf(FolderRole.INBOX), FolderRole.INBOX, "", true, entries.sumOf { it.unread }),
        MenuFolder(MailScope.Starred(null), FolderRole.STARRED, "", true, if (counts.starred) folders.sumOf { it.starred } else 0),
    )
    return FolderMenu(
        entries,
        account,
        when {
            entries.isEmpty() -> emptyList()
            account == null -> merged(folders, top = top.isNotEmpty(), counts, app.order)
            else -> ofAccount(account.id, folders.filter { it.accountId == account.id }, alone = only != null, top = top.isNotEmpty(), counts, app.order)
        },
        inboxOnly = account != null && account.id in app.localOnly,
        outbox = app.outbox,
        drafts = app.drafts,
        top = top,
        arranged = app.accountsArranged || app.order.folders != DEFAULT_FOLDER_ORDER || accounts.any { ownArranged(it.id, folders, app.order) },
    )
}

private fun ownArranged(id: String, folders: List<FolderRow>, order: SidebarOrder): Boolean {
    val saved = order.own[id] ?: return false
    val own = folders.filter { it.accountId == id && it.role == FolderRole.CUSTOM }.map { it.path }
    return own.orderedBy(saved) { it } != own
}

/** The fixed folders that are not listed in the order: they stand on top. */
private val onTop = listOf(FolderRole.INBOX, FolderRole.STARRED)

/** The fixed folders a mail address can have in all accounts; the others are Gmail's copies, which only a single account lists. */
private val merging = setOf(FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.SPAM, FolderRole.TRASH)

/** [top]: the inbox and the starred mails are in [FolderMenu.top]. */
private fun merged(folders: List<FolderRow>, top: Boolean, counts: Counts, order: SidebarOrder): List<MenuFolder> {
    val roles = (listOf(FolderRole.INBOX) + order.folders.filter { it in merging })
        .filter { role -> role == FolderRole.INBOX || folders.any { it.role == role } }
        .map { role -> MenuFolder(MailScope.AllOf(role), role, "", true, folders.filter { it.role == role }.sumOf { it.counted(counts) }) }
    if (top) return roles.drop(1)
    return roles.take(1) + MenuFolder(MailScope.Starred(null), FolderRole.STARRED, "", true, if (counts.starred) folders.sumOf { it.starred } else 0) + roles.drop(1)
}

/** [alone]: the only account, so its inbox is the inbox the app starts with. */
private fun ofAccount(id: String, folders: List<FolderRow>, alone: Boolean, top: Boolean, counts: Counts, order: SidebarOrder): List<MenuFolder> {
    val own = folders.map {
        val scope = if (alone && it.role == FolderRole.INBOX) MailScope.AllOf(FolderRole.INBOX) else MailScope.Folder(it.id)
        MenuFolder(scope, it.role, it.name, false, it.counted(counts), it.path)
    }
    val starred = MenuFolder(MailScope.Starred(id), FolderRole.STARRED, "", false, if (counts.starred) folders.sumOf { it.starred } else 0)
        .takeIf { !top && folders.none { it.role == FolderRole.STARRED } }
    val all = own + listOfNotNull(starred)
    val fixed = onTop + order.folders
    val custom = all.filter { it.role == FolderRole.CUSTOM }.orderedBy(order.own[id].orEmpty(), MenuFolder::path)
    val rest = all.filter { it.role != FolderRole.CUSTOM }
    return rest.sortedBy { fixed.indexOf(it.role).let { place -> if (place < 0) Int.MAX_VALUE else place } } + custom
}

/**
 * The number a folder shows: the unread mails of an inbox always; those of the other folders if asked for; in spam and trash,
 * if asked for, all mails that lie there instead.
 */
private fun FolderRow.counted(counts: Counts) = when {
    role == FolderRole.INBOX -> unread
    (role == FolderRole.SPAM || role == FolderRole.TRASH) && counts.cleanup -> total
    counts.allFolders -> unread
    else -> 0
}
