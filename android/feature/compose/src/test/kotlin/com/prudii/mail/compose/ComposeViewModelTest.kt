package com.prudii.mail.compose

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ComposeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val host = FakeComposeHost()
    private val closed = mutableListOf<ComposeClosed>()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun TestScope.model(saved: SavedStateHandle = SavedStateHandle(), h: FakeComposeHost = host): ComposeViewModel {
        val model = ComposeViewModel(h, 1, saved, clock = { 14 * 3600_000L })
        backgroundScope.launch(dispatcher) { model.closing.collect { closed += it } }
        runCurrent()
        return model
    }

    private fun ComposeViewModel.editing() = ui.value as ComposeUi.Editing
    private fun text(s: String) = TextFieldValue(s, TextRange(s.length))

    @Test fun showsTheStoredDraft() = runTest(dispatcher) {
        val stored = blankDraft().copy(subject = "Hallo", text = "Text")
        val m = model(h = FakeComposeHost(stored))
        assertEquals("Hallo", m.editing().form.subject.text)
        assertEquals("Text", m.editing().form.body.text)
        assertEquals("a", m.editing().form.accountId)
    }

    @Test fun savesHalfASecondAfterTheLastChange() = runTest(dispatcher) {
        val m = model()
        m.setBody(text("Hal"))
        advanceTimeBy(400)
        m.setBody(text("Hallo"))
        advanceTimeBy(400)
        assertEquals(0, host.saves.size)
        advanceTimeBy(150)
        runCurrent()
        assertEquals(1, host.saves.size)
        assertEquals("Hallo", host.saves.single().text)
        assertEquals(14 * 3600_000L, m.editing().savedAt)
    }

    @Test fun killedAfterTyping() = runTest(dispatcher) {
        val first = model()
        first.setSubject(text("Betreff"))
        first.setBody(text("Hallo Mara"))
        first.setTo(text("mara@example.test"))
        advanceTimeBy(600)
        runCurrent()
        // The process ends: a new model reads only the draft id and what is stored.
        val saved = SavedStateHandle()
        val second = model(saved)
        assertEquals("Hallo Mara", second.editing().form.body.text)
        assertEquals("Betreff", second.editing().form.subject.text)
        assertEquals("mara@example.test", second.editing().form.to.text)
        assertEquals(listOf("mara@example.test"), host.stored.value!!.draft.to.map { it.address })
        assertEquals(setOf(DRAFT_ID), saved.keys())
        assertEquals(1L, saved.get<Long>(DRAFT_ID))
    }

    @Test fun killedAfterTypingWithStop() = runTest(dispatcher) {
        val m = model()
        m.setBody(text("Hallo"))
        m.onStop()
        runCurrent()
        assertEquals("Hallo", host.stored.value!!.draft.text)
    }

    @Test fun emptyIsRemoved() = runTest(dispatcher) {
        val m = model()
        m.setBody(text("  "))
        m.close()
        runCurrent()
        assertEquals(1, host.discarded)
        assertNull(host.stored.value)
        assertEquals(listOf(ComposeClosed.EMPTY), closed)
    }

    @Test fun onlyTheSignatureIsEmpty() = runTest(dispatcher) {
        val m = ComposeViewModel(host, 1, SavedStateHandle(), signature = { "-- \nAlex" })
        runCurrent()
        m.setBody(text("-- \nAlex"))
        m.close()
        runCurrent()
        assertEquals(1, host.discarded)
    }

    @Test fun closedIsKept() = runTest(dispatcher) {
        val m = model()
        m.setSubject(text("Betreff"))
        m.close()
        runCurrent()
        assertEquals(0, host.discarded)
        assertEquals("Betreff", host.stored.value!!.draft.subject)
        assertEquals(listOf(ComposeClosed.KEPT), closed)
    }

    @Test fun discardRemovesIt() = runTest(dispatcher) {
        val m = model()
        m.setSubject(text("Betreff"))
        m.discard()
        runCurrent()
        assertEquals(1, host.discarded)
        assertEquals(listOf(ComposeClosed.DISCARDED), closed)
    }

    @Test fun saveFails() = runTest(dispatcher) {
        val m = model()
        host.failSaves = 1
        m.setBody(text("Wichtig"))
        advanceTimeBy(600)
        runCurrent()
        assertEquals(ComposeNotice.SAVE_FAILED, m.editing().notice)
        assertEquals("Wichtig", m.editing().form.body.text)
        assertEquals(0, host.saves.size)
        // The next try runs.
        m.setBody(text("Wichtig!"))
        advanceTimeBy(600)
        runCurrent()
        assertEquals("Wichtig!", host.saves.single().text)
        assertNull(m.editing().notice)
    }

    @Test fun saveFailsAtClose() = runTest(dispatcher) {
        val m = model()
        host.failSaves = 1
        m.setBody(text("Wichtig"))
        m.close()
        runCurrent()
        assertTrue(closed.isEmpty())
        assertEquals(ComposeNotice.SAVE_FAILED, m.editing().notice)
        m.close()
        runCurrent()
        assertEquals(listOf(ComposeClosed.KEPT), closed)
        assertEquals("Wichtig", host.stored.value!!.draft.text)
    }

    @Test fun anEmptyAccountListAtFirstKeepsTheScreen() = runTest(dispatcher) {
        val h = FakeComposeHost(accounts = emptyList())
        val m = model(h = h)
        assertTrue(closed.isEmpty())
        h.accountList.value = listOf(ACCOUNT_A, ACCOUNT_B)
        runCurrent()
        assertTrue(closed.isEmpty())
        assertEquals("a", m.editing().form.accountId)
        assertEquals(2, m.editing().accounts.size)
    }

    @Test fun aFailingDiscardHasItsOwnNotice() = runTest(dispatcher) {
        host.failDiscard = true
        val m = model()
        m.setBody(text("Hallo"))
        m.discard()
        runCurrent()
        assertEquals(ComposeNotice.DISCARD_FAILED, m.editing().notice)
        assertTrue(closed.isEmpty())
    }

    @Test fun accountGone() = runTest(dispatcher) {
        val m = model()
        m.setBody(text("Hallo"))
        host.removeAccount("a")
        runCurrent()
        assertEquals(listOf(ComposeClosed.ACCOUNT_GONE), closed)
        // A late save does not bring it back or crash.
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1, closed.size)
    }

    @Test fun senderCanBeChanged() = runTest(dispatcher) {
        val m = model()
        m.setAccount("b")
        m.onStop()
        runCurrent()
        assertEquals("b", host.stored.value!!.draft.accountId)
    }

    @Test fun selectionAloneDoesNotSave() = runTest(dispatcher) {
        val m = model()
        m.setBody(text("Hallo"))
        advanceTimeBy(600)
        runCurrent()
        m.setBody(TextFieldValue("Hallo", TextRange(2)))
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1, host.saves.size)
        assertEquals(TextRange(2), m.editing().form.body.selection)
    }

    @Test fun addressesAreParsed() = runTest(dispatcher) {
        val m = model()
        m.setCc(text("\"Klein, Mara\" <mara@example.test>; b@example.test"))
        m.onStop()
        runCurrent()
        val cc = host.stored.value!!.draft.cc
        assertEquals(listOf("mara@example.test", "b@example.test"), cc.map { it.address })
        assertEquals("Klein, Mara", cc.first().name)
    }

    private val picked = android.net.Uri.parse("content://example.test/doc/Plan.pdf")

    @Test fun rowWhileTheFileLoads() = runTest(dispatcher) {
        val m = model()
        host.gate = kotlinx.coroutines.CompletableDeferred()
        m.addFile(picked)
        runCurrent()
        assertEquals(listOf("Plan.pdf" to PendingState.LOADING), m.editing().pending.map { it.name to it.state })
        host.gate!!.complete(Unit)
        runCurrent()
        assertTrue(m.editing().pending.isEmpty())
        assertNull(m.editing().notice)
    }

    @Test fun aFileThatIsTooLargeGetsARow() = runTest(dispatcher) {
        val m = model()
        host.added = com.prudii.mail.data.AddResult.TooLarge
        m.addFile(picked)
        runCurrent()
        assertEquals(PendingState.TOO_LARGE, m.editing().pending.single().state)
        assertNull(m.editing().notice)
        m.dropPending(m.editing().pending.single().key)
        assertTrue(m.editing().pending.isEmpty())
    }

    @Test fun sourceGone() = runTest(dispatcher) {
        val m = model()
        host.added = com.prudii.mail.data.AddResult.Unreadable
        m.addFile(picked)
        runCurrent()
        val row = m.editing().pending.single()
        assertEquals(PendingState.FAILED, row.state)
        host.added = com.prudii.mail.data.AddResult.Added(1)
        m.retryFile(row.key)
        runCurrent()
        assertTrue(m.editing().pending.isEmpty())
        assertEquals(2, host.addedTo.size)
        host.added = com.prudii.mail.data.AddResult.Unreadable
        m.addFile(picked)
        runCurrent()
        m.dropPending(m.editing().pending.single().key)
        assertTrue(m.editing().pending.isEmpty())
    }

    @Test fun fullStorageIsANotice() = runTest(dispatcher) {
        val m = model()
        host.added = com.prudii.mail.data.AddResult.NoSpace
        m.addFile(picked)
        runCurrent()
        assertEquals(ComposeNotice.NO_SPACE, m.editing().notice)
        assertTrue(m.editing().pending.isEmpty())
    }

    @Test fun pickerResultAfterRotationGoesToTheSameDraft() = runTest(dispatcher) {
        val saved = SavedStateHandle()
        val first = model(saved)
        first.addFile(picked)
        runCurrent()
        // the turn makes a new model for the same draft; the picker answers to it
        val second = model(saved)
        second.addFile(picked)
        runCurrent()
        assertEquals(listOf(1L, 1L), host.addedTo)
        assertEquals(1L, second.draftId)
    }

    @Test fun staleStackWithoutDraftCloses() = runTest(dispatcher) {
        model(h = FakeComposeHost(null))
        assertEquals(listOf(ComposeClosed.GONE), closed)
    }

    @Test fun focusIsKept() = runTest(dispatcher) {
        val m = model()
        m.focused(ComposeField.SUBJECT)
        assertEquals(ComposeField.SUBJECT, m.editing().focus)
    }
}
