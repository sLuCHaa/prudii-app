package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SendNoticeTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    @Test
    fun doubleTapOnUndoRunsOnce() = runTest(dispatcher) {
        val model = MainViewModel(SavedStateHandle())
        val notice = SendNotice.Sending(7, 0)
        model.showSendNotice(notice)
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val undo: suspend (Long) -> Undone = { calls++; gate.await(); Undone.BACK }
        model.undoSend(notice, undo)
        model.undoSend(notice, undo)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(Screen.Compose(7), model.shown.value)
        assertEquals(null, model.sendNotices.value)
    }

    @Test
    fun theDraftOpensWithoutTheActivity() = runTest(dispatcher) {
        // The model outlives a turn of the screen: the result of the undo lands in it, not in a view.
        val model = MainViewModel(SavedStateHandle())
        val notice = SendNotice.Sending(9, 0)
        model.showSendNotice(notice)
        val gate = CompletableDeferred<Unit>()
        model.undoSend(notice) { gate.await(); Undone.BACK }
        runCurrent()
        assertEquals(Screen.Inbox, model.shown.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(Screen.Compose(9), model.shown.value)
    }

    @Test
    fun theReopenedDraftGetsAFreshStateHolder() = runTest(dispatcher) {
        val model = MainViewModel(SavedStateHandle())
        val store = androidx.lifecycle.ViewModelStore()
        val old = object : androidx.lifecycle.ViewModel() {}
        store.put(model.composeKey(7), old)
        val notice = SendNotice.Sending(7, 0)
        model.showSendNotice(notice)
        model.undoSend(notice) { Undone.BACK }
        runCurrent()
        val key = model.composeKey(7)
        assertEquals(null, store.get(key))
    }

    @Test
    fun tooLateTellsSo() = runTest(dispatcher) {
        val model = MainViewModel(SavedStateHandle())
        val notice = SendNotice.Sending(3, 0)
        model.showSendNotice(notice)
        model.undoSend(notice) { Undone.TOO_LATE }
        runCurrent()
        assertTrue(model.sendNotices.value is SendNotice.TooLate)
        assertEquals(Screen.Inbox, model.shown.value)
    }

    @Test
    fun everyPendingUndoStaysReachable() {
        val model = MainViewModel(SavedStateHandle())
        val first = SendNotice.Sending(1, 0)
        val second = SendNotice.Sending(2, 1)
        model.showSendNotice(first)
        model.showSendNotice(second)
        assertSame(second, model.sendNotices.value)
        assertTrue(model.hideSendNotice(second))
        assertSame(first, model.sendNotices.value)
        assertTrue(model.hideSendNotice(first))
        assertFalse(model.hideSendNotice(first))
        assertEquals(null, model.sendNotices.value)
    }

    @Test
    fun aLaterNoticeDoesNotEatAnUndo() {
        val model = MainViewModel(SavedStateHandle())
        val first = SendNotice.Sending(1, 0)
        val late = SendNotice.TooLate(1)
        model.showSendNotice(first)
        model.showSendNotice(late)
        assertSame(late, model.sendNotices.value)
        model.hideSendNotice(late)
        assertSame(first, model.sendNotices.value)
    }
}
