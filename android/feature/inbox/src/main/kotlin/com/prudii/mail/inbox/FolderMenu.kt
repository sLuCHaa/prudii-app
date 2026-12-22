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

/** COUNT_ONLY: the mails of the account are not shown so far. */
enum class AccountStatus { SYNCED, RUNNING, LOGIN, COUNT_ONLY }

data class MenuFolder(
    val scope: MailScope,
    val role: FolderRole,
    /** The server's name; shown only if [role] is CUSTOM. */
    val name: String,
    /** Spans several accounts. */
    val merged: Boolean,
    val unread: Int,
)

internal fun folderMenu(accounts: List<AccountEntity>, folders: List<FolderRow>, app: HostState, chosen: String?): FolderMenu {
    val entries = accounts.map { account ->
        val inbox = folders.find { it.accountId == account.id && it.role == FolderRole.INBOX }
        MenuAccount(
            account.id, account.name, account.color, inbox?.unread ?: 0, inbox?.syncedAt,
            when (account.id) {
                in app.countOnly -> AccountStatus.COUNT_ONLY
                in app.needsLogin -> AccountStatus.LOGIN
                in app.fetching -> AccountStatus.RUNNING
                else -> AccountStatus.SYNCED
            },
        )
    }
    val only = entries.singleOrNull()
    val account = only ?: entries.find { it.id == chosen }
    val shown = folders.filter { it.accountId !in app.countOnly }
    return FolderMenu(
        entries,
        account,
        when {
            entries.isEmpty() || account?.status == AccountStatus.COUNT_ONLY -> emptyList()
            account == null -> merged(shown)
            else -> ofAccount(account.id, shown.filter { it.accountId == account.id }, alone = only != null)
        },
    )
}

private val fixed =
    listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.SPAM, FolderRole.TRASH)

/** Gmail's copies of mails from other folders follow the usual folders. */
private val order = fixed + listOf(FolderRole.STARRED, FolderRole.IMPORTANT, FolderRole.ALL, FolderRole.CUSTOM)

private fun merged(folders: List<FolderRow>): List<MenuFolder> {
    val roles = fixed.filter { role -> role == FolderRole.INBOX || folders.any { it.role == role } }
        .map { role -> MenuFolder(MailScope.AllOf(role), role, "", true, folders.filter { it.role == role }.sumOf { it.counted }) }
    return roles.take(1) + MenuFolder(MailScope.Starred(null), FolderRole.STARRED, "", true, 0) + roles.drop(1)
}

/** [alone]: the only account, so its inbox is the inbox the app starts with. */
private fun ofAccount(id: String, folders: List<FolderRow>, alone: Boolean): List<MenuFolder> {
    val own = folders.map {
        val scope = if (alone && it.role == FolderRole.INBOX) MailScope.AllOf(FolderRole.INBOX) else MailScope.Folder(it.id)
        MenuFolder(scope, it.role, it.name, false, it.counted)
    }
    val starred = MenuFolder(MailScope.Starred(id), FolderRole.STARRED, "", false, 0)
        .takeIf { folders.none { it.role == FolderRole.STARRED } }
    return (own + listOfNotNull(starred)).sortedBy { order.indexOf(it.role) }
}

/** Elsewhere the number would only distract. */
private val FolderRow.counted
    get() = if (role == FolderRole.INBOX || role == FolderRole.SPAM || role == FolderRole.CUSTOM) unread else 0
