package com.prudii.mail.inbox

import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.FolderRole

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
)

data class MenuAccount(
    val id: String,
    val name: String,
    val color: Int,
    /** Unread mails in the inbox. */
    val unread: Int,
    val syncedAt: Long?,
    val status: AccountStatus,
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
            account == null -> merged(folders, onTop = top.isNotEmpty(), counts)
            else -> ofAccount(account.id, folders.filter { it.accountId == account.id }, alone = only != null, onTop = top.isNotEmpty(), counts)
        },
        inboxOnly = account != null && account.id in app.localOnly,
        outbox = app.outbox,
        drafts = app.drafts,
        top = top,
    )
}

private val fixed =
    listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.SPAM, FolderRole.TRASH)

/** Gmail's copies of mails from other folders follow the usual folders. */
private val order = fixed + listOf(FolderRole.STARRED, FolderRole.IMPORTANT, FolderRole.ALL, FolderRole.CUSTOM)

/** [onTop]: the inbox and the starred mails are in [FolderMenu.top]. */
private fun merged(folders: List<FolderRow>, onTop: Boolean, counts: Counts): List<MenuFolder> {
    val roles = fixed.filter { role -> role == FolderRole.INBOX || folders.any { it.role == role } }
        .map { role -> MenuFolder(MailScope.AllOf(role), role, "", true, folders.filter { it.role == role }.sumOf { it.counted(counts) }) }
    if (onTop) return roles.drop(1)
    return roles.take(1) + MenuFolder(MailScope.Starred(null), FolderRole.STARRED, "", true, if (counts.starred) folders.sumOf { it.starred } else 0) + roles.drop(1)
}

/** [alone]: the only account, so its inbox is the inbox the app starts with. */
private fun ofAccount(id: String, folders: List<FolderRow>, alone: Boolean, onTop: Boolean, counts: Counts): List<MenuFolder> {
    val own = folders.map {
        val scope = if (alone && it.role == FolderRole.INBOX) MailScope.AllOf(FolderRole.INBOX) else MailScope.Folder(it.id)
        MenuFolder(scope, it.role, it.name, false, it.counted(counts))
    }
    val starred = MenuFolder(MailScope.Starred(id), FolderRole.STARRED, "", false, if (counts.starred) folders.sumOf { it.starred } else 0)
        .takeIf { !onTop && folders.none { it.role == FolderRole.STARRED } }
    return (own + listOfNotNull(starred)).sortedBy { order.indexOf(it.role) }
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
