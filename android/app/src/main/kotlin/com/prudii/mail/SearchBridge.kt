package com.prudii.mail

import com.prudii.mail.inbox.SearchHistory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** The last searches live in the app settings. */
class SearchBridge(private val settings: AppSettings) : SearchHistory {
    private val list = MutableStateFlow(settings.recentSearches)
    override val recent: Flow<List<String>> = list

    override fun add(query: String) = query.replace(Regex("\\s+"), " ").trim().let { q -> set(listOf(q) + list.value.filter { !it.equals(q, ignoreCase = true) }) }
    override fun remove(query: String) = set(list.value - query)
    override fun clear() = set(emptyList())

    private fun set(value: List<String>) {
        settings.recentSearches = value
        list.value = settings.recentSearches
    }
}
