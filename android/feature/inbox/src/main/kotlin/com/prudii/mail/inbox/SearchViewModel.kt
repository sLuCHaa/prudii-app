package com.prudii.mail.inbox

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.SearchFilter
import com.prudii.mail.data.search
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The last searches. Kept on the device, never written to the log. */
interface SearchHistory {
    val recent: Flow<List<String>>
    fun add(query: String)
    fun remove(query: String)
    fun clear()
}

/** What the person typed has to rest this long before the search starts. */
const val SEARCH_DELAY_MS = 250L
private const val ACTIVE = "search-active"
private const val INPUT = "search-input"
private const val UNREAD = "search-unread"
private const val FILES = "search-files"
private const val SINCE = "search-since"
private const val RECENT_DAYS = 30L
private const val DAY_MS = 86_400_000L

/** The search of the mails on this device: the input, its filters, and the hits of the input that has come to rest. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(
    private val history: SearchHistory,
    private val saved: SavedStateHandle,
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayMs: Long = SEARCH_DELAY_MS,
    private val source: (String, SearchFilter) -> Flow<PagingData<MailRow>>,
) : ViewModel() {
    constructor(repository: MailRepository, history: SearchHistory, saved: SavedStateHandle, clock: () -> Long = System::currentTimeMillis) :
        this(history, saved, clock, SEARCH_DELAY_MS, { input, filter -> repository.search(input, filter) })

    val active: StateFlow<Boolean> = saved.getStateFlow(ACTIVE, false)
    val input: StateFlow<String> = saved.getStateFlow(INPUT, "")
    private val unread = saved.getStateFlow(UNREAD, false)
    private val files = saved.getStateFlow(FILES, false)
    private val recentOnly = saved.getStateFlow(SINCE, false)

    /** The filters as the person set them. */
    val filter: StateFlow<SearchFilter> = combine(unread, files, recentOnly) { u, f, r ->
        SearchFilter(since = if (r) clock() - RECENT_DAYS * DAY_MS else null, unread = u, withFiles = f)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchFilter())

    /** Whether any filter is set. */
    val filtered: StateFlow<Boolean> = combine(unread, files, recentOnly) { u, f, r -> u || f || r }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val unreadOnly: StateFlow<Boolean> get() = unread
    val withFiles: StateFlow<Boolean> get() = files
    val lastDays: StateFlow<Boolean> get() = recentOnly

    /** The input once it rested; empty input counts at once. Newer input always replaces older. */
    val settled: StateFlow<String> = input.map { it.trim() }.debounce { if (it.isEmpty()) 0L else delayMs }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, saved.get<String>(INPUT).orEmpty().trim())

    val recent: StateFlow<List<String>> = history.recent.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The hits of [settled]. flatMapLatest drops the answer to an old input as soon as a new one rests. */
    val results: Flow<PagingData<MailRow>> = combine(settled, filter) { text, filter -> text to filter }
        .flatMapLatest { (text, filter) -> if (text.isEmpty()) flowOf(PagingData.empty()) else source(text, filter) }
        .cachedIn(viewModelScope)

    fun open() = saved.set(ACTIVE, true)

    fun close() {
        saved[ACTIVE] = false
        saved[INPUT] = ""
    }

    fun type(text: String) { saved[INPUT] = text }

    fun clear() = type("")

    /** A recent search is tried again. */
    fun use(query: String) { saved[INPUT] = query }

    /** The person has seen what the search found: it joins the last searches. */
    fun keep() {
        val text = input.value.trim()
        if (text.isNotEmpty()) history.add(text)
    }

    fun toggleUnread() { saved[UNREAD] = !unread.value }
    fun toggleFiles() { saved[FILES] = !files.value }
    fun toggleRecent() { saved[SINCE] = !recentOnly.value }

    fun removeFilters() {
        saved[UNREAD] = false
        saved[FILES] = false
        saved[SINCE] = false
    }

    fun forget(query: String) = history.remove(query)
    fun forgetAll() = history.clear()
}
