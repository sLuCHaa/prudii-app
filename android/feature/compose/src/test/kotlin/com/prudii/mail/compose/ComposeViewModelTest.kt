package com.prudii.mail.compose

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftKind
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
        val m = ComposeViewModel(host, 1, SavedStateHandle(), signature = { _, _ -> "-- \nAlex" })
        runCurrent()
        m.setBody(text("-- \nAlex"))
        m.close()
        runCurrent()
        assertEquals(1, host.discarded)
    }

    private fun withHtml(): FakeComposeHost = FakeComposeHost().also {
        it.accountHtml["a"] = "<p>Sig A</p>"
        it.accountHtml["b"] = "<p>Sig B</p>"
    }

    @Test fun removed_signature_stays_removed_after_account_change() = runTest(dispatcher) {
        val h = withHtml()
        val m = model(h = h)
        assertEquals("<p>Sig A</p>", m.editing().signatureHtml)
        m.removeSignature()
        runCurrent()
        assertNull(m.editing().signatureHtml)
        assertEquals("", h.draftHtml)
        m.setAccount("b")
        runCurrent()
        assertNull(m.editing().signatureHtml)
        assertEquals("", h.draftHtml)
    }

    @Test fun failed_signature_removal_is_told() = runTest(dispatcher) {
        val h = withHtml()
        val m = model(h = h)
        h.failSignature = true
        m.removeSignature()
        runCurrent()
        assertEquals(ComposeNotice.SAVE_FAILED, m.editing().notice)
    }

    @Test fun account_change_swaps_html_signature() = runTest(dispatcher) {
        val h = withHtml()
        val m = model(h = h)
        assertEquals("<p>Sig A</p>", h.draftHtml)
        m.setAccount("b")
        runCurrent()
        assertEquals("<p>Sig B</p>", m.editing().signatureHtml)
        assertEquals("<p>Sig B</p>", h.draftHtml)
        h.accountHtml.remove("a")
        m.setAccount("a")
        runCurrent()
        assertNull(m.editing().signatureHtml)
        assertNull(h.draftHtml)
    }

    @Test fun only_html_signature_is_empty_draft() = runTest(dispatcher) {
        val h = withHtml()
        val m = model(h = h)
        assertEquals("<p>Sig A</p>", m.editing().signatureHtml)
        m.close()
        runCurrent()
        assertEquals(1, h.discarded)
        assertEquals(listOf(ComposeClosed.EMPTY), closed)
    }

    private fun TestScope.signed(
        text: String, kind: DraftKind = DraftKind.NEW, h: FakeComposeHost = FakeComposeHost(blankDraft().copy(text = text, kind = kind)),
    ): ComposeViewModel {
        val m = ComposeViewModel(h, 1, SavedStateHandle(), signature = { id, _ -> if (id == "a") "Gruß\nAlex" else "Beste Grüße\nAnna" })
        runCurrent()
        return m
    }

    @Test fun changingTheSenderOfAnOldDraftLeavesOneSignature() = runTest(dispatcher) {
        val h = FakeComposeHost(blankDraft().copy(text = "Hallo\n\nGruß\nAlex"))
        h.accountHtml["b"] = "<p>Anna</p>"
        val m = signed("", h = h)
        m.setAccount("b")
        runCurrent()
        assertEquals("Hallo", m.editing().form.body.text)
        assertEquals("<p>Anna</p>", m.editing().signatureHtml)
        assertEquals("<p>Anna</p>", h.draftHtml)
    }

    @Test fun oldDraftWithTextSignatureGetsNoSecondOne() = runTest(dispatcher) {
        val h = FakeComposeHost(blankDraft().copy(text = "Hallo\n\nGruß\nAlex"))
        h.accountHtml["a"] = "<p>Alex</p>"
        val m = signed("", h = h)
        assertNull(m.editing().signatureHtml)
        assertNull(h.draftHtml)
        assertEquals("Hallo\n\nGruß\nAlex", m.editing().form.body.text)
    }

    @Test fun aSignatureTheUserChangedStaysInTheText() = runTest(dispatcher) {
        val m = signed("Hallo\n\nGruß\nAlex Morgen")
        m.setAccount("b")
        assertEquals("Hallo\n\nGruß\nAlex Morgen", m.editing().form.body.text)
        assertEquals("b", m.editing().form.accountId)
    }

    @Test fun ownTextIsNeverChanged() = runTest(dispatcher) {
        // The signature words stand inside a line the user wrote, and the text after the signature is the user's.
        val m = signed("Danke, Gruß\nAlex")
        m.setAccount("b")
        assertEquals("Danke, Gruß\nAlex", m.editing().form.body.text)
        val n = signed("Gruß\nAlex\n\nPS: bis morgen")
        n.setAccount("b")
        assertEquals("Gruß\nAlex\n\nPS: bis morgen", n.editing().form.body.text)
    }

    @Test fun aNewDraftKeepsItsEmptyTextWhenTheSenderChanges() = runTest(dispatcher) {
        val h = FakeComposeHost(blankDraft().copy(text = "", accountId = "a"))
        h.accountHtml["a"] = "<p>A</p>"
        h.accountHtml["b"] = "<p>B</p>"
        val n = ComposeViewModel(h, 1, SavedStateHandle(), signature = { id, _ -> if (id == "a") "Gruß\nAlex" else "Anna" })
        runCurrent()
        assertEquals("<p>A</p>", n.editing().signatureHtml)
        n.setAccount("b")
        runCurrent()
        assertEquals("", n.editing().form.body.text)
        assertEquals("<p>B</p>", n.editing().signatureHtml)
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

    // ---- Task 14: send and undo ----

    private fun ready(to: String = "an@example.test", body: String = "Hallo") =
        FakeComposeHost(blankDraft().copy(to = com.prudii.mail.rules.parseAddresses(to), subject = "Betreff", text = body))

    @Test fun sendQueuesOnceAndCloses() = runTest(dispatcher) {
        val h = ready()
        val m = model(h = h)
        m.send()
        assertTrue(m.editing().sending)
        runCurrent()
        assertEquals(1, h.sent.size)
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun doubleTap() = runTest(dispatcher) {
        val h = ready()
        h.sendGate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        // two taps, or Ctrl+Enter and a tap, in the same moment: nothing runs between the calls
        m.send()
        m.send()
        runCurrent()
        m.send()
        runCurrent()
        h.sendGate!!.complete(Unit)
        runCurrent()
        assertEquals(1, h.sent.size)
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun latestTextIsSent() = runTest(dispatcher) {
        val h = ready(body = "")
        val m = model(h = h)
        m.setBody(text("Hallo Welt"))
        // the 500 ms have not passed: the last character is only in the form
        m.send()
        runCurrent()
        assertEquals("Hallo Welt", h.sent.single()!!.draft.text)
    }

    @Test fun sendWaitsForASaveThatIsRunning() = runTest(dispatcher) {
        val h = ready(body = "")
        val m = model(h = h)
        m.setBody(text("alt"))
        advanceTimeBy(501)
        m.setBody(text("alt neu"))
        m.send()
        runCurrent()
        assertEquals("alt neu", h.sent.single()!!.draft.text)
    }

    @Test fun fieldsAreLockedWhileSending() = runTest(dispatcher) {
        val h = ready()
        h.sendGate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        m.send()
        runCurrent()
        m.setBody(text("zu spaet"))
        m.setTo(text("x@example.test"))
        advanceTimeBy(2000)
        h.sendGate!!.complete(Unit)
        runCurrent()
        assertEquals("Hallo", h.sent.single()!!.draft.text)
        assertTrue(h.saves.none { it.text == "zu spaet" })
    }

    @Test fun blockers() = runTest(dispatcher) {
        fun case(h: FakeComposeHost, expected: SendBlocker, account: SenderAccount? = null): ComposeViewModel {
            val m = model(h = h)
            m.send()
            runCurrent()
            assertEquals(expected, m.editing().blocker)
            assertFalse(m.editing().sending)
            assertEquals(0, h.sent.size)
            assertTrue(closed.isEmpty())
            return m
        }
        case(FakeComposeHost(blankDraft().copy(subject = "x", text = "x")), SendBlocker.NoRecipient)
        case(ready("kaputt"), SendBlocker.BadRecipient("kaputt"))
        case(ready("a@example.test, mueller@exämple"), SendBlocker.BadRecipient("mueller@exämple"))
        val noServer = FakeComposeHost(blankDraft().copy(to = listOf(com.prudii.mail.rules.Recipient("an@example.test"))), listOf(ACCOUNT_A.copy(canSend = false)))
        case(noServer, SendBlocker.NoServer)
        val loading = ready().also { it.stored.value = it.stored.value!!.copy(files = listOf(file(1, "a.pdf", "application/pdf", 10).copy(state = com.prudii.mail.data.db.FileState.LOADING))) }
        case(loading, SendBlocker.FileLoading)
        val failed = ready().also { it.stored.value = it.stored.value!!.copy(files = listOf(file(1, "a.pdf", "application/pdf", 10).copy(state = com.prudii.mail.data.db.FileState.FAILED))) }
        case(failed, SendBlocker.FileFailed)
        val big = ready().also { it.stored.value = it.stored.value!!.copy(files = listOf(file(1, "a.pdf", "application/pdf", com.prudii.mail.data.MAX_FILES_BYTES + 1))) }
        case(big, SendBlocker.TooLarge)
    }

    @Test fun blockerIsRedactedAndGoesAway() = runTest(dispatcher) {
        assertFalse(SendBlocker.BadRecipient("geheim@example.test").toString().contains("geheim"))
        val h = ready("kaputt")
        val m = model(h = h)
        m.send()
        runCurrent()
        m.setTo(text("an@example.test"))
        assertNull(m.editing().blocker)
    }

    @Test fun aRowStillLoadingBlocksSending() = runTest(dispatcher) {
        val h = ready()
        h.gate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        m.addFile(android.net.Uri.parse("content://example.test/a"))
        runCurrent()
        m.send()
        runCurrent()
        assertEquals(SendBlocker.FileLoading, m.editing().blocker)
        assertEquals(0, h.sent.size)
    }

    @Test fun noSpace() = runTest(dispatcher) {
        val h = ready()
        h.sendAnswer = QueueMail.NoSpace
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(ComposeNotice.NO_SPACE, m.editing().notice)
        assertFalse(m.editing().sending)
        assertTrue(closed.isEmpty())
        h.sendAnswer = QueueMail.Queued(1)
        m.send()
        runCurrent()
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun aFailingSendKeepsTheDraft() = runTest(dispatcher) {
        val h = ready()
        h.sendFails = true
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(ComposeNotice.SEND_FAILED, m.editing().notice)
        assertFalse(m.editing().sending)
        assertTrue(closed.isEmpty())
    }

    @Test fun aFailedSaveDoesNotSend() = runTest(dispatcher) {
        val h = ready(body = "")
        val m = model(h = h)
        m.setBody(text("neu"))
        h.failSaves = 1
        m.send()
        runCurrent()
        assertEquals(0, h.sent.size)
        assertEquals(ComposeNotice.SAVE_FAILED, m.editing().notice)
        assertFalse(m.editing().sending)
    }

    @Test fun draftGoneWhileSending() = runTest(dispatcher) {
        val h = ready()
        h.sendAnswer = QueueMail.DraftGone
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(listOf(ComposeClosed.GONE), closed)
    }

    @Test fun alreadyQueuedIsDone() = runTest(dispatcher) {
        val h = ready()
        h.sendAnswer = QueueMail.AlreadyQueued
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun asksAboutAMissingAttachment() = runTest(dispatcher) {
        val h = ready(body = "Im Anhang findest du den Plan.")
        val m = model(h = h)
        m.send()
        runCurrent()
        assertTrue(m.editing().askAttachment)
        assertFalse(m.editing().sending)
        assertEquals(0, h.sent.size)
        m.dismissAsk()
        assertFalse(m.editing().askAttachment)
        m.send(withoutAttachment = true)
        runCurrent()
        assertEquals(1, h.sent.size)
    }

    @Test fun noQuestionWithAFileOrWithoutTheWord() = runTest(dispatcher) {
        val withFile = ready(body = "Anbei der Plan.").also { it.stored.value = it.stored.value!!.copy(files = listOf(file(1, "a.pdf", "application/pdf", 10))) }
        val a = model(h = withFile)
        a.send()
        runCurrent()
        assertEquals(1, withFile.sent.size)
    }

    @Test fun theSignatureDoesNotCount() = runTest(dispatcher) {
        val h = ready(body = "Danke!\n\n-- \nDiese Mail und alle Anhänge sind vertraulich.")
        val m = ComposeViewModel(h, 1, SavedStateHandle(), signature = { _, _ -> "-- \nDiese Mail und alle Anhänge sind vertraulich." }, clock = { 1 })
        runCurrent()
        m.send()
        runCurrent()
        assertFalse(m.editing().askAttachment)
        assertEquals(1, h.sent.size)
    }

    @Test fun anEmptySubjectDoesNotStop() = runTest(dispatcher) {
        val h = FakeComposeHost(blankDraft().copy(to = com.prudii.mail.rules.parseAddresses("an@example.test"), text = "Hallo"))
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(1, h.sent.size)
    }

    @Test fun afterSendingNothingIsSavedAgain() = runTest(dispatcher) {
        val h = ready()
        val m = model(h = h)
        m.send()
        runCurrent()
        val saves = h.saves.size
        m.onStop()
        m.close()
        runCurrent()
        assertEquals(saves, h.saves.size)
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun filesAreFrozenWhileSending() = runTest(dispatcher) {
        val h = ready()
        h.sendGate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        m.send()
        runCurrent()
        m.addFile(android.net.Uri.parse("content://example.test/a"))
        m.removeFile(5)
        m.useOriginal(5, true)
        runCurrent()
        assertTrue(h.addedTo.isEmpty())
        assertTrue(h.originals.isEmpty())
        assertTrue(h.removed.isEmpty())
    }

    @Test fun anExceptionAfterTheRowWasWrittenStillCounts() = runTest(dispatcher) {
        val h = ready()
        h.sendFails = true
        h.queuedDespiteFailure = true
        val m = model(h = h)
        m.send()
        runCurrent()
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }


    @Test fun aFileStillBeingNamedStopsTheSend() = runTest(dispatcher) {
        val h = ready()
        h.nameGate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        m.addFile(picked)
        m.send()
        runCurrent()
        assertEquals(SendBlocker.FileLoading, m.editing().blocker)
        assertTrue(h.sent.isEmpty())
    }

    @Test fun backWhileAFileLoadsKeepsTheDraft() = runTest(dispatcher) {
        val h = FakeComposeHost()
        h.gate = kotlinx.coroutines.CompletableDeferred()
        val m = model(h = h)
        m.addFile(picked)
        runCurrent()
        m.close()
        runCurrent()
        assertEquals(0, h.discarded)
        assertEquals(listOf(ComposeClosed.KEPT), closed)
    }

    @Test fun twoTapsOnCloseOfAnEmptyDraftEndOnce() = runTest(dispatcher) {
        val m = model()
        m.close()
        m.close()
        runCurrent()
        assertEquals(listOf(ComposeClosed.EMPTY), closed)
    }

    @Test fun aMailInTheOutboxAfterARestartIsNotADraft() = runTest(dispatcher) {
        val h = FakeComposeHost()
        h.queuedDespiteFailure = true
        model(h = h)
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test fun discardOfAQueuedMailTellsTheTruth() = runTest(dispatcher) {
        val h = FakeComposeHost()
        val m = model(h = h)
        h.queuedDespiteFailure = true
        h.discardAnswer = false
        m.discard()
        runCurrent()
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }
}
