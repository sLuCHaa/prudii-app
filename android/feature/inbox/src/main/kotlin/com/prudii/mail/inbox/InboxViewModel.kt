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
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.sync.MailActions
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

private const val SCOPE = "scope"
private const val FILTER = "filter"
private const val DISMISSED = "dismissed"
private const val ACCOUNT = "account"
private const val MAIL = "mail"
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

    /** Ends with the list it caches. */
    private var listScope: CoroutineScope? = null
    private val view = MutableStateFlow(
        restoredScope().let { scope ->
            val filter = MailFilter.entries.find { it.name == saved.get<String>(FILTER) } ?: MailFilter.ALL
            val dismissed = saved.get<ArrayList<String>>(DISMISSED).orEmpty().toSet()
            View(scope, filter, list(scope, filter), dismissed, account = saved[ACCOUNT])
        },
    )

    /** Null until the accounts are known. */
    val state: StateFlow<InboxState?> = combine(
        combine(repository.accounts(), repository.folders(), ::Pair),
        repository.failedOps().map { it.size }.distinctUntilChanged(),
        host.states,
        view,
        day,
    ) { (accounts, folders), failed, app, view, day ->
        val open = view.scope as? MailScope.Folder
        if (open != null && folders.none { it.id == open.id }) open(Inbox)
        inboxState(accounts, folders, failed, app, view, day, zone())
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val openId = MutableStateFlow(saved.get<Long>(MAIL))

    /** Null if no mail is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val openMail: StateFlow<OpenMail?> = openId.flatMapLatest { id ->
        if (id == null) flowOf(null) else repository.mail(id).map { if (it == null) OpenMail.Gone(id) else OpenMail.Shown(id, it) }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), openId.value?.let { OpenMail.Loading(it) })

    init {
        fetchFolder(view.value.scope)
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
        saved[SCOPE] = scope.saved()
        view.update {
            View(scope, it.filter, list(scope, it.filter), dismissed = it.dismissed, opening = it.opening, account = it.account)
        }
        fetchFolder(scope)
    }

    /** Shows the folders of an account in the menu, or those of all accounts. The list stays. */
    fun choose(accountId: String?) {
        saved[ACCOUNT] = accountId
        view.update { it.copy(account = accountId) }
    }

    /** The list the app starts with. */
    fun openInbox() {
        choose(null)
        open(Inbox)
    }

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
        view.update { it.copy(filter = filter, mails = list(it.scope, filter), selection = emptySet()) }
    }

    fun fetchAll() = host.fetchAll()
    fun openAccounts() = host.openAccounts()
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

    private fun setOlder(scope: MailScope, older: OlderTry?) =
        view.update { if (it.scope == scope) it.copy(older = older) else it }

    private fun setDismissed(change: (Set<String>) -> Set<String>) {
        view.update { it.copy(dismissed = change(it.dismissed)) }
        saved[DISMISSED] = ArrayList(view.value.dismissed)
    }

    private fun fetchFolder(scope: MailScope) {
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
        return Pager(PagingConfig(PAGE, enablePlaceholders = true)) { repository.mails(scope, filter) }
            .flow.cachedIn(cache)
            .combine(day) { mails, _ -> grouped(mails, clock(), zone()) }
    }

    private fun restoredScope(): MailScope = saved.get<String>(SCOPE)?.let(::savedScope) ?: Inbox
}

private fun grouped(mails: PagingData<MailRow>, now: Long, zone: ZoneId): PagingData<InboxItem> =
    mails.map { InboxItem.Mail(it, dateGroup(it.receivedAt, now, zone)) }
        .insertSeparators { before, after ->
            if (after == null || before?.group == after.group) null else InboxItem.Header(after.group)
        }
