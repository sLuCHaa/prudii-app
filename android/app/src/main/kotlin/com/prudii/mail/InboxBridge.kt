package com.prudii.mail

import com.prudii.mail.account.FetchOutcome
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailSort
import com.prudii.mail.inbox.Counts
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.SwipeSides
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.withShown
import com.prudii.mail.inbox.FirstFetch
import com.prudii.mail.inbox.HostState
import com.prudii.mail.inbox.InboxHost
import com.prudii.mail.inbox.UpdateOffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.shareIn

/** Connects the mail list with the fetches. Logins and the battery are settled on the account screen. */
internal class InboxBridge(
    private val sync: AppSync,
    online: Flow<Boolean>,
    scope: CoroutineScope,
    private val targets: AccountTargets,
    /** The version on offer for the note in the inbox; none in a build without the update module. */
    updates: Flow<UpdateOffer?> = flowOf(null),
    private val later: () -> Unit = {},
) : InboxHost {
    /** Worked out once for all who watch, and only while somebody does. */
    override val states: Flow<HostState> = combine(sync.states, online, sync.settings.changes, sync.boxes.counts(), updates) { state, up, _, counts, offer ->
        hostState(state, up, SwipeSides(sync.settings.swipeRight, sync.settings.swipeLeft), counts, sync.settings.hideStarredInInbox,
            Counts(sync.settings.countAllFolders, sync.settings.countCleanup, sync.settings.countStarred), sync.settings.mailSort,
            sync.settings.sidebarOrder(state.accounts.map { it.account.id }), sync.accountsReordered, offer)
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    override val firstFetches: Flow<List<FirstFetch>> = sync.firstFetches
    override fun fetch(accountId: String) = sync.fetch(accountId)

    override fun fetchAll() = sync.currentState().accounts.forEach { sync.fetch(it.account.id) }
    override fun signInAgain(accountId: String) = targets.signInAgain(accountId)
    override fun fixPause() = targets.fixPause()
    override fun openAccounts() = targets.openAccounts()
    override fun openOutbox() = targets.openOutbox()
    override fun openDrafts() = targets.openDrafts()
    override fun openSettings() = targets.openSettings()
    override fun openUpdates() = targets.openUpdates()
    override fun laterUpdate() = later()

    override fun setFolderOrder(shown: List<FolderRole>) {
        sync.settings.folderOrder = sync.settings.folderOrder.withShown(shown)
    }

    override fun setOwnFolders(accountId: String, shown: List<String>) {
        sync.settings.arrangeOwnFolders(accountId, shown)
    }

    override fun setAccountOrder(ids: List<String>) = sync.reorderAccounts(ids)

    override fun resetOrder() {
        sync.settings.resetFolderOrder()
        sync.resetAccountOrder()
    }

    override suspend fun openFolder(folderId: Long) = sync.mail.openFolder(folderId)
    override suspend fun openAll(role: FolderRole) = sync.mail.openAll(role)
    override suspend fun loadOlder(scope: MailScope): OlderResult = sync.mail.loadOlder(scope)
}

internal fun hostState(state: AppState, online: Boolean, swipe: SwipeSides = SwipeSides(), counts: BoxCounts = BoxCounts(), hideStarred: Boolean = false, shown: Counts = Counts(), sort: MailSort = MailSort.DATE_DESC, order: SidebarOrder = SidebarOrder(), accountsArranged: Boolean = false, update: UpdateOffer? = null) = HostState(
    online = online,
    fetching = state.accounts.filter { it.fetching }.ids(),
    needsLogin = state.accounts.filter { it.needsLogin }.associate { it.account.id to it.loginSince },
    pause = state.pause,
    failing = state.accounts.filter { it.outcome.isTrouble }.ids(),
    runs = state.accounts.associate { it.account.id to it.run },
    known = state.accounts.ids(),
    localOnly = state.accounts.filter { it.account.server.kind == AccountKind.POP3 }.ids(),
    serverDelete = state.accounts.filter { it.account.server.kind == AccountKind.POP3 && it.account.server.pop3Rule.withLocal }.ids(),
    swipe = swipe,
    outbox = counts.outbox,
    drafts = counts.drafts,
    outboxTrouble = counts.trouble,
    hideStarred = hideStarred,
    counts = shown,
    sort = sort,
    order = order,
    accountsArranged = accountsArranged,
    update = update,
)

private fun List<AccountState>.ids() = mapTo(mutableSetOf()) { it.account.id }

internal val FetchOutcome?.isTrouble
    get() = when (this) {
        is FetchOutcome.Failed, FetchOutcome.TimedOut, FetchOutcome.PasswordMissing, FetchOutcome.PasswordUnavailable -> true
        is FetchOutcome.Ok, FetchOutcome.LoginRejected, FetchOutcome.Waiting, null -> false
    }

/** Whether there is a network at all; whether the server answers shows only when fetching. */
internal fun onlineStates(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(true)
        }

        override fun onLost(network: Network) {
            trySend(false)
        }
    }
    // Without a network, the callback says nothing. Before it, or this could overwrite something newer.
    trySend(manager.activeNetwork != null)
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
