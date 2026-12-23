package com.prudii.mail.inbox

import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.SearchFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val scheduler = StandardTestDispatcher()

    @After fun tearDown() = Dispatchers.resetMain()

    private class History : SearchHistory {
        val list = MutableStateFlow(emptyList<String>())
        override val recent: Flow<List<String>> = list
        override fun add(query: String) { list.value = listOf(query) + list.value.filter { it != query } }
        override fun remove(query: String) { list.value = list.value - query }
        override fun clear() { list.value = emptyList() }
    }

    private val asked = mutableListOf<Pair<String, SearchFilter>>()
    private val history = History()

    private fun TestScope.model(source: (String, SearchFilter) -> Flow<PagingData<MailRow>> = { q, f -> asked += q to f; flowOf(PagingData.empty()) }): SearchViewModel {
        Dispatchers.setMain(scheduler)
        val model = SearchViewModel(history, SavedStateHandle(), { 1_000_000_000L }, 250, source)
        backgroundScope.launch(scheduler) { model.results.collect {} }
        backgroundScope.launch(scheduler) { model.settled.collect {} }
        return model
    }

    @Test fun typing() = runTest(scheduler) {
        val model = model()
        runCurrent()
        model.type("m"); advanceTimeBy(100); model.type("me"); advanceTimeBy(100); model.type("mes")
        advanceTimeBy(249)
        assertTrue("nothing before the pause", asked.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("mes"), asked.map { it.first })
    }

    @Test fun anOldAnswerNeverReplacesANewerOne() = runTest(scheduler) {
        val slow = CompletableDeferred<Unit>()
        val shown = mutableListOf<String>()
        val model = model { q, _ ->
            flow {
                if (q == "alt") slow.await()
                shown += q
                emit(PagingData.empty())
            }
        }
        model.type("alt"); advanceTimeBy(300); runCurrent()
        model.type("neu"); advanceTimeBy(300); runCurrent()
        slow.complete(Unit); runCurrent()
        assertEquals(listOf("neu"), shown)
    }

    @Test fun emptyInputSearchesNothing() = runTest(scheduler) {
        val model = model()
        model.type("   "); advanceTimeBy(1_000); runCurrent()
        assertTrue(asked.isEmpty())
    }

    @Test fun filtersReachTheSearch() = runTest(scheduler) {
        val model = model()
        model.type("messe"); advanceTimeBy(300); runCurrent()
        model.toggleUnread(); model.toggleFiles(); model.toggleRecent(); runCurrent()
        val last = asked.last().second
        assertTrue(last.unread && last.withFiles)
        assertEquals(1_000_000_000L - 30L * 86_400_000L, last.since)
        assertTrue(model.filtered.value)
        model.removeFilters(); runCurrent()
        assertEquals(SearchFilter(), asked.last().second)
        assertFalse(model.filtered.value)
    }

    @Test fun historyHoldsWhatWasLookedAt() = runTest(scheduler) {
        val model = model()
        model.type("  messe  "); model.keep()
        model.type("rechnung"); model.keep()
        assertEquals(listOf("rechnung", "messe"), model.recent.value.ifEmpty { history.list.value })
        model.forget("messe")
        assertEquals(listOf("rechnung"), history.list.value)
        model.forgetAll()
        assertTrue(history.list.value.isEmpty())
    }

    @Test fun closingForgetsTheInput() = runTest(scheduler) {
        val model = model()
        model.open(); model.type("x")
        assertTrue(model.active.value)
        model.close()
        assertFalse(model.active.value)
        assertEquals("", model.input.value)
    }
}
