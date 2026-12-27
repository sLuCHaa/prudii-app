package com.prudii.mail.inbox

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.insertSeparators
import androidx.paging.map
import com.prudii.mail.data.FailedOp
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeSides
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.sync.MailActions
import com.prudii.mail.sync.QueueResult
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

private const val SCOPE = "scope"
private const val FILTER = "filter"
private const val DISMISSED = "dismissed"
private const val ACCOUNT = "account"
private const val MAIL = "mail"
private const val SELECTION = "selection"
private const val PAGE = 30

private val Inbox = MailScope.AllOf(FolderRole.INBOX)

class InboxViewModel(
    private val repository: MailRepository,
    private val actions: MailActions,
    private val host: InboxHost,
    private val saved: SavedStateHandle,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    private val day = MutableStateFlow(today())

    /** Whether the inboxes leave out starred mails; follows the setting. */
    private val hideStarred = MutableStateFlow(false)

    /** The order of the lists; follows the setting. */
    private val sort = MutableStateFlow(MailSort.DATE_DESC)

    /** Ends with the list it caches. */
    private var listScope: CoroutineScope? = null
    private val view = MutableStateFlow(
        restoredScope().let { scope ->
            val filter = MailFilter.entries.find { it.name == saved.get<String>(FILTER) } ?: MailFilter.ALL
            val dismissed = saved.get<ArrayList<String>>(DISMISSED).orEmpty().toSet()
            val selection = saved.get<LongArray>(SELECTION)?.toSet().orEmpty()
            View(scope, filter, list(scope, filter), dismissed, selection, account = saved[ACCOUNT])
        },
    )

    /** Null until the accounts are known. */
    val state: StateFlow<InboxState?> = combine(
        combine(repository.accounts(), hideStarred.flatMapLatest { repository.folders(it) }, ::Pair),
        repository.failedOps().map { it.size }.distinctUntilChanged(),
        host.states,
        view,
        day,
    ) { (accounts, folders), failed, app, view, day ->
        val scope = view.scope
        // A new account reaches the database a moment after the settings.
        val unsure = accounts.isEmpty() && app.known.isNotEmpty()
        val gone = when (scope) {
            is MailScope.Folder -> folders.none { it.id == scope.id }
            is MailScope.Starred -> !unsure && scope.accountId != null && accounts.none { it.id == scope.accountId }
            is MailScope.AllOf -> false
        }
        if (gone) open(Inbox)
        if (unsure) null else inboxState(accounts, folders, failed, app, view, day, zone())
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The accounts the card is about: those of the inboxes in view; null in any other list. */
    private val cardAccounts: Flow<Set<String>?> = combine(view.map { it.scope }.distinctUntilChanged(), repository.accounts(), repository.folders()) { scope, accounts, folders ->
        when (scope) {
            is MailScope.AllOf -> accounts.mapTo(mutableSetOf()) { it.id }.takeIf { scope.role == FolderRole.INBOX }
            is MailScope.Folder -> folders.find { it.id == scope.id }?.takeIf { it.role == FolderRole.INBOX }?.let { setOf(it.accountId) }
            is MailScope.Starred -> null
        }
    }.distinctUntilChanged()

    /** The card before the one now; null if none stands. */
    private var card: FirstFetchCard? = null

    /**
     * The first fetch over the inboxes. Kept out of [state]: every new number would draw the header, the chips and the list again.
     * A finished card stands for 4 seconds and then goes, also when it is unfolded.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val firstFetchCard: StateFlow<FirstFetchCard?> = combine(host.firstFetches, cardAccounts, ::Pair)
        .distinctUntilChanged()
        .onStart { card = null }
        .transformLatest { (all, ids) ->
            val shown = if (ids == null) null else firstFetchCard(card, all.filter { it.accountId in ids })
            card = shown
            emit(shown)
            if (shown?.done == true) {
                delay(CARD_LINGER_MILLIS)
                card = null
                emit(null)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val shownNotice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = shownNotice.asStateFlow()

    /** Answers to an undo that wait for the end of the notice shown. They get their time when it is their turn. */
    private val lateAnswers = ArrayDeque<(at: Long) -> Notice>()

    private val shownOverlay = MutableStateFlow<Overlay?>(null)
    val overlay: StateFlow<Overlay?> = shownOverlay.asStateFlow()

    /** Null until they are known. */
    val failed: StateFlow<List<FailedOp>?> =
        repository.failedOps().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The POP3 accounts: nothing about them is said to be on a server. */
    val localOnly: StateFlow<Set<String>> =
        host.states.map { it.localOnly }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** What swiping a row does on each side. */
    val swipes: StateFlow<SwipeSides> =
        host.states.map { it.swipe }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SwipeSides())

    /** Each time mails were taken back. */
    internal val undone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Whether the first mails have come in; they do that once, not after a turn of the screen or in another folder. */
    internal var entered = false

    private val shownGap = MutableStateFlow<Gap?>(null)

    /** Set while mails leave the list by the user's hand or come back. */
    internal val gap: StateFlow<Gap?> = shownGap.asStateFlow()

    /** Called before the mails go, as the list has to know the place of its rows by then. */
    internal fun makeRoom(back: Boolean) {
        shownGap.value = Gap(back)
    }

    internal fun gapSettled(gap: Gap) {
        shownGap.compareAndSet(gap, null)
    }

    /** Mails the user is just moving away: they are not "gone". */
    private var leaving = emptySet<Long>()

    private val openId = MutableStateFlow(saved.get<Long>(MAIL))

    /** Null if no mail is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val openMail: StateFlow<OpenMail?> = openId.flatMapLatest { id ->
        if (id == null) flowOf(null)
        else repository.mail(id).map { if (it != null) OpenMail.Shown(id, it) else if (id in leaving) null else OpenMail.Gone(id) }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), openId.value?.let { OpenMail.Loading(it) })

    init {
        fetchFolder(view.value.scope)
        viewModelScope.launch {
            host.states.map { it.hideStarred }.distinctUntilChanged().collect { hide ->
                if (hide == hideStarred.value) return@collect
                hideStarred.value = hide
                view.update { it.copy(mails = list(it.scope, it.filter)) }
            }
        }
        viewModelScope.launch {
            host.states.map { it.sort }.distinctUntilChanged().collect { order ->
                if (order == sort.value) return@collect
                sort.value = order
                view.update { it.copy(mails = list(it.scope, it.filter)) }
            }
        }
        viewModelScope.launch { followSelection() }
        // Without a time, only the end of the refusal tells that the next one is new.
        viewModelScope.launch {
            host.states.map { it.needsLogin.keys }.distinctUntilChanged().collect { refused ->
                setDismissed { keys -> keys.filterTo(mutableSetOf()) { loginOf(it).let { id -> id == null || id in refused } } }
            }
        }
    }

    /** Shows another set of mails and fetches it if it is a folder. */
    fun open(scope: MailScope) {
        if (scope == view.value.scope) return
        closeMail()
        entered = true
        shownGap.value = null // of the other list
        saved[SCOPE] = scope.saved()
        view.update {
            View(scope, it.filter, list(scope, it.filter), dismissed = it.dismissed, opening = it.opening, account = it.account)
        }
        fetchFolder(scope)
    }

    /**
     * Shows the folders of an account in the menu, or those of all accounts, and opens the inbox of the account, or all inboxes.
     * An account without an inbox leaves the list as it is.
     */
    fun choose(accountId: String?) {
        saved[ACCOUNT] = accountId
        view.update { it.copy(account = accountId) }
        if (accountId == null) return open(Inbox)
        viewModelScope.launch {
            val inbox = repository.folders().first().find { it.accountId == accountId && it.role == FolderRole.INBOX }
            if (inbox != null && view.value.account == accountId) open(MailScope.Folder(inbox.id))
        }
    }

    /** The list the app starts with. */
    fun openInbox() = choose(null)

    /** Marks the mail as read, once: the user may take that back while it stays open. */
    fun openMail(id: Long) {
        if (id == openId.value) return
        saved[MAIL] = id
        openId.value = id
        viewModelScope.launch {
            if (repository.mail(id).first()?.row?.read == false) actions.markRead(setOf(id), true)
        }
    }

    fun closeMail() {
        saved[MAIL] = null
        openId.value = null
    }

    fun setFilter(filter: MailFilter) {
        if (filter == view.value.filter) return
        saved[FILTER] = filter.name
        entered = true
        shownGap.value = null
        view.update { it.copy(filter = filter, mails = list(it.scope, filter), selection = emptySet(), picked = emptyMap()) }
    }

    /** Selects the mail or takes it out of the selection. */
    fun toggle(row: MailRow) = view.update {
        if (row.id in it.selection) it.copy(selection = it.selection - row.id, picked = it.picked - row.id)
        else it.copy(selection = it.selection + row.id, picked = it.picked + (row.id to row))
    }

    fun clearSelection() = unselect(view.value.selection)

    /** True once the mails are on their way; false if they stay where they are. */
    /** Moves mails to a folder of their account. Mails of another account stay where they are and the user is told. */
    fun moveTo(mailIds: Set<Long>, folderId: Long): Deferred<Boolean> =
        move(mailIds, { actions.moveTo(it, folderId) }) { Went.FOLDER }

    /** Opens the mail below ([older]) or above the open one in its folder. Nothing happens at the end of the list. */
    fun step(older: Boolean) {
        val id = openId.value ?: return
        viewModelScope.launch { val v = view.value; repository.neighbour(id, older, v.scope, v.filter, hideStarred.value, sort.value)?.let(::openMail) }
    }

    fun archive(mailIds: Set<Long>): Deferred<Boolean> = move(mailIds, actions::archive) { targets ->
        when {
            FolderRole.ALL !in targets -> Went.ARCHIVE
            targets.size == 1 -> Went.ALL_MAIL
            else -> Went.ARCHIVE_OR_ALL_MAIL
        }
    }

    /** Asks first if the mails lie [inTrash]; then the result is null. */
    fun remove(mailIds: Set<Long>, inTrash: Boolean): Deferred<Boolean>? {
        if (!inTrash) return move(mailIds, actions::trash) { Went.TRASH }
        viewModelScope.launch {
            val accounts = repository.rows(mailIds).first().mapTo(mutableSetOf()) { it.accountId }
            shownOverlay.value = Overlay.DeleteForever(mailIds, deleteKind(accounts, host.states.first()))
        }
        return null
    }

    /** The user has said yes to [Overlay.DeleteForever]. */
    fun deleteForever(mailIds: Set<Long>) {
        closeOverlay()
        move(mailIds, actions::deleteForever) { Went.DELETED }
    }

    /** Asks before the trash of the open folder, or of all accounts, is emptied. Does nothing outside a trash. */
    fun askEmptyTrash() {
        val scope = view.value.scope
        viewModelScope.launch {
            val trashes = repository.folders().first().filter {
                it.role == FolderRole.TRASH && when (scope) {
                    is MailScope.Folder -> it.id == scope.id
                    is MailScope.AllOf -> scope.role == FolderRole.TRASH
                    is MailScope.Starred -> false
                }
            }
            if (trashes.isEmpty()) return@launch
            val ids = trashes.mapTo(mutableSetOf()) { it.accountId }
            val names = repository.accounts().first().filter { it.id in ids }.map { it.name }
            shownOverlay.value = Overlay.EmptyTrash(trashes.mapTo(mutableSetOf()) { it.id }, names, deleteKind(ids, host.states.first()), ids.size > 1)
        }
    }

    /** The user has said yes to [Overlay.EmptyTrash]. */
    fun emptyTrash(folders: Set<Long>) {
        closeOverlay()
        makeRoom(back = false)
        act {
            val result = actions.emptyTrash(folders)
            if (result is QueueResult.Queued && result.accounts.isNotEmpty()) {
                shownNotice.value = Notice.Emptied(waiting = !host.states.first().online, clock())
            }
        }
    }

    fun markRead(rows: List<MailRow>, read: Boolean) = act {
        change(rows.filter { it.read != read }) { actions.markRead(it, read) }
        unselect(rows.ids())
    }

    fun star(rows: List<MailRow>, starred: Boolean) = act {
        change(rows.filter { it.starred != starred }) { actions.star(it, starred) }
        unselect(rows.ids())
    }

    /** Takes back what the notice tells, and says so if it is too late for some of it. */
    internal fun undo(notice: Notice.Moved) {
        // Only once, however often it is tapped.
        if (!shownNotice.compareAndSet(notice, null)) return
        makeRoom(back = true)
        act {
            val (back, open) = actions.undo(notice.opIds)
            if (back > 0) undone.tryEmit(Unit)
            if (back < notice.opIds.size) lateAnswers += { at -> Notice.Late(notice.went, back, open, notice.opIds.size, at, notice.local) }
            showLateAnswer()
        }
    }

    internal fun age(notice: Notice): Long = clock() - notice.at

    internal fun hide(notice: Notice) {
        if (shownNotice.compareAndSet(notice, null)) showLateAnswer()
    }

    private fun showLateAnswer() {
        if (shownNotice.value == null) shownNotice.value = lateAnswers.removeFirstOrNull()?.invoke(clock())
    }

    fun showFailed() {
        shownOverlay.value = Overlay.FailedActions
    }

    fun closeOverlay() {
        shownOverlay.value = null
    }

    fun retry(opId: Long) = act { actions.retry(opId) }
    fun discard(opId: Long) = act { actions.discard(opId) }

    fun fetchAll() = host.fetchAll()

    /** The card's "try again". */
    fun retryFetch(accountId: String) = host.fetch(accountId)
    fun openAccounts() = host.openAccounts()
    fun openOutbox() = host.openOutbox()
    fun openDrafts() = host.openDrafts()
    fun openSettings() = host.openSettings()
    fun laterUpdate() = host.laterUpdate()
    fun openUpdates() = host.openUpdates()
    fun setFolderOrder(shown: List<FolderRole>) = host.setFolderOrder(shown)
    fun setOwnFolders(accountId: String, shown: List<String>) = host.setOwnFolders(accountId, shown)
    fun setAccountOrder(ids: List<String>) = host.setAccountOrder(ids)
    fun resetOrder() = host.resetOrder()
    fun signInAgain(accountId: String) = host.signInAgain(accountId)
    fun fixPause() = host.fixPause()

    /** Hides the banner until its reason is a new one. */
    fun dismiss(banner: Banner) = setDismissed { it + banner.key }

    fun loadOlder() {
        val scope = view.value.scope
        if (view.value.older is OlderTry.Running) return
        viewModelScope.launch {
            if (!host.states.first().online) return@launch setOlder(scope, OlderTry.Offline)
            setOlder(scope, OlderTry.Running)
            val loaded = host.loadOlder(scope)
            val end = when {
                loaded == OlderResult.LOADED -> null
                loaded == OlderResult.FAILED && !host.states.first().online -> OlderTry.Offline
                else -> OlderTry.Ended(loaded, syncTimes(repository.folders().first(), scope))
            }
            setOlder(scope, end)
        }
    }

    /** The screen is seen again, or midnight has passed. */
    fun resumed() {
        day.value = today()
    }

    /** How long the current day still lasts. */
    internal fun millisToMidnight(): Long =
        today().plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli() - clock()

    private fun today(): LocalDate = dayOf(clock(), zone())

    /** What the user has decided is done even if the screen ends meanwhile. */
    private fun act(block: suspend () -> Unit) {
        viewModelScope.launch { withContext(NonCancellable) { block() } }
    }

    private suspend fun change(rows: List<MailRow>, action: suspend (Set<Long>) -> Unit) {
        if (rows.isNotEmpty()) action(rows.ids())
    }

    private fun move(
        mailIds: Set<Long>,
        action: suspend (Set<Long>) -> QueueResult,
        went: (Set<FolderRole>) -> Went,
    ): Deferred<Boolean> {
        val moved = CompletableDeferred<Boolean>()
        makeRoom(back = false)
        act {
            leaving = leaving + mailIds
            val result = action(mailIds)
            if (result is QueueResult.Queued && result.opIds.isNotEmpty()) {
                if (openId.value in mailIds) closeMail()
                val local = result.accounts.isNotEmpty() && host.states.first().localOnly.containsAll(result.accounts)
                shownNotice.value = Notice.Moved(went(result.targets), result.opIds, clock(), local)
            }
            if (result is QueueResult.Queued) unselect(mailIds)
            if (result is QueueResult.NoFolder) {
                val accounts = repository.rows(mailIds).first().distinctBy { it.accountId }.size
                shownNotice.value = Notice.NoFolder(result.role, several = accounts > 1, clock())
            }
            leaving = leaving - mailIds
            moved.complete(result is QueueResult.Queued && result.opIds.isNotEmpty())
        }
        return moved
    }

    private fun unselect(mailIds: Set<Long>) =
        view.update { it.copy(selection = it.selection - mailIds, picked = it.picked - mailIds) }

    /** Saves the selection, keeps its mails up to date and drops those the list no longer shows. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun followSelection() = view.map { it.selection }.distinctUntilChanged()
        .onEach { saved[SELECTION] = it.toLongArray() }
        .flatMapLatest { ids -> repository.rows(ids).map { ids to it } }
        .collect { (asked, rows) ->
            view.update { view ->
                val shown = rows.filter(view::shows).associateBy { it.id }
                val selection = view.selection - (asked - shown.keys)
                view.copy(selection = selection, picked = (view.picked + shown).filterKeys { it in selection })
            }
        }

    private fun setOlder(scope: MailScope, older: OlderTry?) =
        view.update { if (it.scope == scope) it.copy(older = older) else it }

    private fun setDismissed(change: (Set<String>) -> Set<String>) {
        view.update { it.copy(dismissed = change(it.dismissed)) }
        saved[DISMISSED] = ArrayList(view.value.dismissed)
    }

    private fun fetchFolder(scope: MailScope) {
        if (scope is MailScope.AllOf) {
            viewModelScope.launch {
                // The same indicator as for one folder: the folders of the role that are being fetched.
                val ids = repository.folders().first().filter { it.role == scope.role }.map { it.id }.toSet()
                view.update { it.copy(opening = it.opening + ids) }
                try {
                    host.openAll(scope.role)
                } finally {
                    view.update { it.copy(opening = it.opening - ids) }
                }
            }
            return
        }
        if (scope !is MailScope.Folder) return
        viewModelScope.launch {
            view.update { it.copy(opening = it.opening + scope.id) }
            try {
                host.openFolder(scope.id)
            } finally {
                view.update { it.copy(opening = it.opening - scope.id) }
            }
        }
    }

    private fun list(scope: MailScope, filter: MailFilter): Flow<PagingData<InboxItem>> {
        listScope?.cancel()
        val cache = (viewModelScope + Job(viewModelScope.coroutineContext.job)).also { listScope = it }
        // Placeholders keep the positions absolute: after a change, the list finds its place again.
        return Pager(PagingConfig(PAGE, enablePlaceholders = true)) { repository.mails(scope, filter, hideStarred.value, sort.value) }
            .flow.cachedIn(cache)
            .combine(day) { mails, _ -> grouped(mails, clock(), zone(), sort.value) }
    }

    private fun restoredScope(): MailScope = saved.get<String>(SCOPE)?.let(::savedScope) ?: Inbox
}

private fun List<MailRow>.ids() = mapTo(mutableSetOf()) { it.id }

private fun grouped(mails: PagingData<MailRow>, now: Long, zone: ZoneId, sort: MailSort): PagingData<InboxItem> =
    mails.map { InboxItem.Mail(it, dateGroup(it.receivedAt, now, zone)) }
        .insertSeparators { before, after -> separator(before, after, sort) }
