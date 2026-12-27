package com.prudii.mail.inbox

import androidx.paging.PagingData
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.SwipeSides
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.SyncRun
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/** What the screens need from the app; implemented in `app`. */
interface InboxHost {
    val states: Flow<HostState>
    fun fetchAll()
    fun signInAgain(accountId: String)
    fun fixPause()
    fun openAccounts()

    /** The accounts in their first fetch; the card over the inboxes shows them. Not part of [states]: its numbers change all the time. */
    val firstFetches: Flow<List<FirstFetch>> get() = flowOf(emptyList())

    /** Fetches the account now, as the card's retry does. */
    fun fetch(accountId: String) = Unit

    /** The pages of the mails that wait to go out and of the drafts on this device. */
    fun openOutbox() = Unit
    fun openDrafts() = Unit
    fun openSettings() = Unit

    /** The note in the inbox "Version X is available": "Later" holds for this version, "View" opens the page "Updates". */
    fun laterUpdate() = Unit
    fun openUpdates() = Unit

    /** The sidebar as it was arranged. [shown]: the fixed folders on the screen, the others keep their places. */
    fun setFolderOrder(shown: List<FolderRole>) = Unit

    /** [shown]: the paths of the own folders of the account. */
    fun setOwnFolders(accountId: String, shown: List<String>) = Unit
    fun setAccountOrder(ids: List<String>) = Unit

    /** Folders and accounts as they were before anybody arranged them. */
    fun resetOrder() = Unit

    /** Fetches the folder unless it is fresh; returns when that is done. */
    suspend fun openFolder(folderId: Long)

    /** The same for the folders of this kind in all accounts, e.g. all inboxes. */
    suspend fun openAll(role: FolderRole) = Unit

    /** Loads the next older mails into the database. */
    suspend fun loadOlder(scope: MailScope): OlderResult
}

data class HostState(
    val online: Boolean,
    val fetching: Set<String>,
    /** Accounts whose login was refused, with the time if it is known. */
    val needsLogin: Map<String, Long?>,
    val pause: LongRange?,
    /** Accounts whose last fetch went wrong for another reason than the login. */
    val failing: Set<String> = emptySet(),
    /** What the fetches of the accounts have told, also those nobody asked for. */
    val runs: Map<String, SyncRun> = emptyMap(),
    /** All accounts of the settings; a new one reaches the database a moment later. */
    val known: Set<String> = emptySet(),
    /** POP3 accounts: their folders and actions exist on this device only. */
    val localOnly: Set<String> = emptySet(),
    /** The POP3 accounts among them whose rule deletes on the server too when a mail is deleted for good. */
    val serverDelete: Set<String> = emptySet(),
    /** What swiping a row does; the settings decide. */
    val swipe: SwipeSides = SwipeSides(),
    /** Mails in the outbox that still count, and drafts on this device; both for all accounts. */
    val outbox: Int = 0,
    val drafts: Int = 0,
    /** Mails in the outbox that failed or need an answer. */
    val outboxTrouble: Int = 0,
    /** Starred mails are left out of the inboxes (and their unread counts); the setting decides. */
    val hideStarred: Boolean = false,
    /** Which folders show a number; the settings decide. */
    val counts: Counts = Counts(),
    /** The order of the lists; the settings decide. Day headers stand only if it is by date. */
    val sort: MailSort = MailSort.DATE_DESC,
    /** The order of the folders in the sidebar; the settings decide. */
    val order: SidebarOrder = SidebarOrder(),
    /** The accounts do not stand in the order they were added. */
    val accountsArranged: Boolean = false,
    /** A newer version of the app waits and was not put off with "Later"; null: none. */
    val update: UpdateOffer? = null,
)

/** [summary]: the first line of what is new, if the manifest names one. */
data class UpdateOffer(val versionName: String, val summary: String? = null)

/** Which folders show a number: unread in all of them, how many lie in spam and trash, how many are starred. */
data class Counts(val allFolders: Boolean = false, val cleanup: Boolean = true, val starred: Boolean = false)

/** Only one is shown at a time. */
sealed interface Banner {
    data object Offline : Banner
    data class LoginExpired(val accountId: String, val name: String, val since: Long?) : Banner
    data class Paused(val from: Long, val to: Long) : Banner
    data class ActionsFailed(val count: Int) : Banner
    data class OutboxTrouble(val count: Int) : Banner

    /** Last of all: a new version of the app. */
    data class Update(val versionName: String, val summary: String? = null) : Banner
}

/** The end of the list. */
enum class Older { HIDDEN, READY, LOADING, OFFLINE, FAILED }

data class InboxState(
    /** The server's name of a folder; shown only if [role] is CUSTOM, the others have a word in every language. */
    val title: String,
    val role: FolderRole,
    val scope: MailScope,
    val filter: MailFilter,
    val syncing: Set<String>,
    /** The fetches of the accounts in the scope. */
    val runs: Map<String, SyncRun>,
    val upToDate: Int,
    /** Accounts in the scope. */
    val accounts: Int,
    val syncedAt: Long?,
    val banner: Banner?,
    val selection: Set<Long>,
    /** The mails of [selection]; may lag behind it. */
    val picked: List<MailRow>,
    /** Null if the scope spans all accounts. */
    val accountName: String?,
    /** Names and colours of the accounts, in their order. */
    val names: Map<String, String>,
    val colors: Map<String, Int>,
    val online: Boolean,
    /** The first fetch of the inbox of an account is not finished. */
    val firstFetch: String?,
    val older: Older,
    val today: LocalDate,
    val zone: ZoneId,
    val menu: FolderMenu,
    /** Belongs to [scope] and [filter]: another flow means another list. */
    val mails: Flow<PagingData<InboxItem>> = emptyFlow(),
) {
    /** The list the app starts with. */
    val atHome: Boolean get() = scope == MailScope.AllOf(FolderRole.INBOX)
    val hasAccounts: Boolean get() = accounts > 0

    /** All inboxes of two accounts or more, which the title says. */
    val allInboxes: Boolean get() = atHome && menu.top.isNotEmpty()
}

/** Where deleting for good takes effect; decides the question. MIXED: the mails of several kinds. */
enum class DeleteKind { SERVER, DEVICE, DEVICE_AND_SERVER, MIXED }

/** What lies over the list and the mail. */
sealed interface Overlay {
    data class DeleteForever(val mailIds: Set<Long>, val kind: DeleteKind) : Overlay

    /** [folders]: the trash folders to empty. [accounts]: the names of their accounts; [shared] if the trash is that of several. */
    data class EmptyTrash(val folders: Set<Long>, val accounts: List<String>, val kind: DeleteKind, val shared: Boolean) : Overlay
    data object FailedActions : Overlay
}

sealed interface InboxItem {
    data class Header(val group: DateGroup) : InboxItem
    data class Mail(val row: MailRow, val group: DateGroup) : InboxItem
}
