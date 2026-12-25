package com.prudii.mail.inbox

import androidx.paging.PagingData
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.SyncRun
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

/** What the user did on the screen. */
internal data class View(
    val scope: MailScope,
    val filter: MailFilter,
    val mails: Flow<PagingData<InboxItem>>,
    val dismissed: Set<String> = emptySet(),
    val selection: Set<Long> = emptySet(),
    /** The mails of the selection, as far as they are read. */
    val picked: Map<Long, MailRow> = emptyMap(),
    /** Folders that are being fetched because they were opened. */
    val opening: Set<Long> = emptySet(),
    val older: OlderTry? = null,
    /** Whose folders the menu shows; null for all accounts. */
    val account: String? = null,
)

/** How the last try to load older mails went, unless it brought some. */
internal sealed interface OlderTry {
    data object Running : OlderTry
    data object Offline : OlderTry

    /** Nothing came, for the reason in [result]; true until a folder was fetched again. */
    data class Ended(val result: OlderResult, val syncedAt: List<Long?>) : OlderTry
}

internal fun inboxState(
    accounts: List<AccountEntity>,
    folders: List<FolderRow>,
    failedActions: Int,
    app: HostState,
    view: View,
    day: LocalDate,
    zone: ZoneId,
): InboxState {
    val scope = view.scope
    val folder = (scope as? MailScope.Folder)?.let { open -> folders.find { it.id == open.id } }
    val role = when (scope) {
        is MailScope.AllOf -> scope.role
        is MailScope.Starred -> FolderRole.STARRED
        is MailScope.Folder -> folder?.role ?: FolderRole.CUSTOM
    }
    val single = folder?.accountId ?: (scope as? MailScope.Starred)?.accountId
    val scopeFolders = folders.inScope(scope)
    val inScope = accounts.filter { account ->
        when {
            single != null -> account.id == single
            role == FolderRole.INBOX || role == FolderRole.STARRED -> true
            else -> scopeFolders.any { it.accountId == account.id }
        }
    }
    val times = inScope.associate { account ->
        val own = scopeFolders.filter { it.accountId == account.id }
        account.id to if (own.any { it.syncedAt == null }) null else own.minOfOrNull { it.syncedAt!! }
    }
    val signedIn = inScope.filter { it.id !in app.needsLogin }
    val upToDate = signedIn.filter { it.id !in app.failing }.mapNotNull { times[it.id] }
    val loadingFirst = signedIn.filter {
        role == FolderRole.INBOX && app.online && times[it.id] == null && it.id in app.fetching
    }
    val allHere = times.values.none { it == null } && scopeFolders.all { it.complete }
    val opening = folders.filter {
        it.id in view.opening && ((scope as? MailScope.Folder)?.id == it.id || (scope as? MailScope.AllOf)?.role == it.role)
    }.map { it.accountId }
    return InboxState(
        title = folder?.name.orEmpty(),
        role = role,
        scope = scope,
        filter = view.filter,
        syncing = inScope.map { it.id }.filterTo(mutableSetOf()) { id ->
            id in app.fetching || id in opening
        },
        runs = inScope.associate { it.id to app.run(it.id, it.id in opening) },
        upToDate = upToDate.size,
        accounts = inScope.size,
        syncedAt = upToDate.minOrNull() ?: times.values.filterNotNull().minOrNull(),
        banner = banner(accounts, failedActions, app, view.dismissed, loadingFirst.firstOrNull()),
        selection = view.selection,
        picked = view.picked.values.toList(),
        accountName = single?.let { id -> accounts.find { it.id == id }?.name },
        names = accounts.associate { it.id to it.name },
        colors = accounts.associate { it.id to it.color },
        online = app.online,
        firstFetch = loadingFirst.firstOrNull()?.name,
        older = when {
            scope is MailScope.Starred || loadingFirst.isNotEmpty() -> Older.HIDDEN
            times.values.all { it == null } || allHere -> Older.HIDDEN
            view.older is OlderTry.Running -> Older.LOADING
            view.older is OlderTry.Offline && !app.online -> Older.OFFLINE
            view.older is OlderTry.Ended && view.older.syncedAt == syncTimes(folders, scope) ->
                if (view.older.result == OlderResult.FAILED) Older.FAILED else Older.HIDDEN
            else -> Older.READY
        },
        today = day,
        zone = zone,
        menu = folderMenu(accounts, folders, app, view.account, app.counts),
        mails = view.mails,
    )
}

/** [opening]: a folder of the account is being fetched; that ends without a word. */
internal fun HostState.run(id: String, opening: Boolean = false): SyncRun =
    (runs[id] ?: SyncRun()).let { it.copy(running = it.running || opening || id in fetching, asked = id in fetching) }

/** Where deleting these mails for good takes effect. */
internal fun deleteKind(accounts: Set<String>, app: HostState): DeleteKind {
    val kinds = accounts.mapTo(mutableSetOf()) {
        when {
            it !in app.localOnly -> DeleteKind.SERVER
            it in app.serverDelete -> DeleteKind.DEVICE_AND_SERVER
            else -> DeleteKind.DEVICE
        }
    }
    return kinds.singleOrNull() ?: if (kinds.isEmpty()) DeleteKind.SERVER else DeleteKind.MIXED
}

/** Login, failed actions, pause, offline, first fetch. */
private fun banner(
    accounts: List<AccountEntity>,
    failedActions: Int,
    app: HostState,
    dismissed: Set<String>,
    loadingFirst: AccountEntity?,
): Banner? =
    accounts.filter { it.id in app.needsLogin }
        .map { Banner.LoginExpired(it.id, it.name, app.needsLogin[it.id]) }
        .firstOrNull { it.key !in dismissed }
        ?: failedActions.takeIf { it > 0 }?.let { Banner.ActionsFailed(it) }
        ?: app.outboxTrouble.takeIf { it > 0 }?.let { Banner.OutboxTrouble(it) }
        ?: app.pause?.let { Banner.Paused(it.first, it.last) }?.takeIf { it.key !in dismissed }
        ?: Banner.Offline.takeIf { !app.online }
        ?: loadingFirst?.let { Banner.FirstFetch(it.name) }

/** The list still shows the mail, apart from the folder. */
internal fun View.shows(row: MailRow): Boolean = (scope !is MailScope.Starred || row.starred) && when (filter) {
    MailFilter.ALL -> true
    MailFilter.UNREAD -> !row.read
    MailFilter.STARRED -> row.starred
    MailFilter.ATTACHMENTS -> row.hasAttachments
}

/** Names the banner together with its reason. */
internal val Banner.key: String
    get() = when (this) {
        is Banner.LoginExpired -> "login:$since:$accountId"
        is Banner.Paused -> "pause:$to"
        else -> toString()
    }

/** The account of a [key] of a login; null for the other banners. */
internal fun loginOf(key: String): String? =
    if (key.startsWith("login:")) key.removePrefix("login:").substringAfter(':') else null

private fun List<FolderRow>.inScope(scope: MailScope) = when (scope) {
    is MailScope.Folder -> filter { it.id == scope.id }
    is MailScope.AllOf -> filter { it.role == scope.role }
    is MailScope.Starred -> filter { it.role == FolderRole.INBOX && (scope.accountId == null || it.accountId == scope.accountId) }
}

internal fun syncTimes(folders: List<FolderRow>, scope: MailScope): List<Long?> =
    folders.inScope(scope).sortedBy { it.id }.map { it.syncedAt }

internal fun MailScope.saved(): String = when (this) {
    is MailScope.Folder -> "folder:$id"
    is MailScope.AllOf -> "all:$role"
    is MailScope.Starred -> "starred:${accountId.orEmpty()}"
}

internal fun savedScope(text: String): MailScope? {
    val value = text.substringAfter(':')
    return when (text.substringBefore(':')) {
        "folder" -> value.toLongOrNull()?.let { MailScope.Folder(it) }
        "all" -> FolderRole.entries.find { it.name == value }?.let { MailScope.AllOf(it) }
        "starred" -> MailScope.Starred(value.ifEmpty { null })
        else -> null
    }
}
