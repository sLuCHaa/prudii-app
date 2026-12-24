package com.prudii.mail.inbox

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.FolderRole
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InboxViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()
    private var now = NOW

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.model(saved: SavedStateHandle = SavedStateHandle()): InboxViewModel {
        val model = InboxViewModel(MailRepository(db), testActions(db), host, saved, { now }, { ZONE })
        backgroundScope.launch(dispatcher) { model.state.collect {} }
        return model
    }

    private val InboxViewModel.now get() = state.value!!

    private fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }

    @Test
    fun theOldestInboxTellsTheTime() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        box.folder("a", syncedAt = SYNCED)
        box.folder("b", syncedAt = SYNCED - 60_000)
        box.folder("b", syncedAt = 1, role = FolderRole.ARCHIVE, path = "Archiv")
        val state = model().now
        assertEquals(SYNCED - 60_000, state.syncedAt)
        assertEquals(2, state.upToDate)
        assertEquals(2, state.accounts)
        assertNull(state.banner)
    }

    @Test
    fun statusCountsAll() = test {
        box.account("a", "Arbeit")
        box.account("o", "Verein", AccountKind.OUTLOOK)
        box.account("p", "Privat", AccountKind.POP3)
        for (id in listOf("a", "o", "p")) box.folder(id)
        host.change { it.copy(localOnly = setOf("p")) }
        val state = model().now
        assertEquals("3 von 3 Konten aktuell", 3, state.upToDate)
        assertEquals(3, state.accounts)
        assertEquals(SYNCED, state.syncedAt)
        assertNull(state.firstFetch)
    }

    @Test
    fun olderForAllKinds() = test {
        box.account("a", "Arbeit")
        box.account("o", "Verein", AccountKind.OUTLOOK)
        box.account("p", "Privat", AccountKind.POP3)
        box.folder("a", onServer = 0)
        box.folder("o", onServer = 0)
        box.folder("p", onServer = 0)
        val model = model()
        assertEquals("nothing left", Older.HIDDEN, model.now.older)
        box.synced("o", SYNCED, onServer = 7)
        assertEquals("Outlook has more", Older.READY, model.now.older)
        box.synced("o", SYNCED, onServer = 0)
        box.synced("p", SYNCED, onServer = 7)
        assertEquals("POP3 has OLDER", Older.READY, model.now.older)
        box.synced("p", SYNCED, onServer = 0)
        assertEquals(Older.HIDDEN, model.now.older)
    }

    @Test
    fun deleteKindsFollowTheAccounts() = test {
        box.account("a", "Arbeit")
        box.account("p", "Privat", AccountKind.POP3)
        box.account("q", "Alt", AccountKind.POP3)
        val a = box.mail(box.folder("a", role = FolderRole.TRASH, path = "T"), "a")
        val p = box.mail(box.folder("p", role = FolderRole.TRASH, path = "T"), "p")
        val q = box.mail(box.folder("q", role = FolderRole.TRASH, path = "T"), "q")
        host.change { it.copy(localOnly = setOf("p", "q"), serverDelete = setOf("q")) }
        val model = model()
        suspend fun kind(vararg ids: Long): DeleteKind {
            model.remove(ids.toSet(), inTrash = true)
            return (model.overlay.value as Overlay.DeleteForever).kind
        }
        assertEquals(DeleteKind.SERVER, kind(a))
        assertEquals(DeleteKind.DEVICE, kind(p))
        assertEquals(DeleteKind.DEVICE_AND_SERVER, kind(q))
        assertEquals(DeleteKind.MIXED, kind(a, p))
        assertEquals(DeleteKind.MIXED, kind(p, q))
    }

    @Test
    fun aFailingAccountIsNotUpToDateAndNotLoading() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        box.folder("a")
        host.change { it.copy(failing = setOf("b")) }
        val state = model().now
        assertEquals(1, state.upToDate)
        assertNull(state.firstFetch)
        assertNull(state.banner)
    }

    @Test
    fun oneBannerAtATimeInTheirOrder() = test {
        box.account("a", "Arbeit")
        box.account("w", "Werkstatt")
        val folder = box.folder("a")
        val op = box.failedOp("a", box.mail(folder, "x"))
        host.change { it.copy(online = false, needsLogin = mapOf("a" to 5L), pause = 1L..2L) }
        val model = model()
        assertEquals(Banner.LoginExpired("a", "Arbeit", 5), model.now.banner)
        host.change { it.copy(needsLogin = emptyMap()) }
        assertEquals(Banner.ActionsFailed(1), model.now.banner)
        host.change { it.copy(outboxTrouble = 2) }
        assertEquals("a failed action comes first", Banner.ActionsFailed(1), model.now.banner)
        db.pendingOpDao().delete(op)
        assertEquals(Banner.OutboxTrouble(2), model.now.banner)
        host.change { it.copy(outboxTrouble = 0) }
        assertEquals(Banner.Paused(1, 2), model.now.banner)
        host.change { it.copy(pause = null) }
        assertEquals(Banner.Offline, model.now.banner)
        host.change { it.copy(online = true, fetching = setOf("w")) }
        assertEquals(Banner.FirstFetch("Werkstatt"), model.now.banner)
        box.folder("w")
        assertNull(model.now.banner)
    }

    @Test
    fun aDismissedBannerComesBackForANewReason() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        host.change { it.copy(needsLogin = mapOf("a" to 5L), pause = 1L..2L) }
        val model = model()
        model.dismiss(model.now.banner!!)
        assertEquals(Banner.Paused(1, 2), model.now.banner)
        assertEquals("still not up to date", 0, model.now.upToDate)
        model.dismiss(model.now.banner!!)
        assertNull(model.now.banner)
        host.change { it.copy(pause = 3L..4L) }
        assertEquals(Banner.Paused(3, 4), model.now.banner)
        host.change { it.copy(needsLogin = mapOf("a" to 6L)) }
        assertEquals(Banner.LoginExpired("a", "Arbeit", 6), model.now.banner)
    }

    @Test
    fun aRefusedLoginWithoutATimeCanBeDismissedOncePerFailure() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        host.change { it.copy(needsLogin = mapOf("a" to null)) }
        val model = model()
        model.dismiss(model.now.banner!!)
        assertNull(model.now.banner)
        host.change { it.copy(needsLogin = emptyMap()) }
        host.change { it.copy(needsLogin = mapOf("a" to null)) }
        assertEquals(Banner.LoginExpired("a", "Arbeit", null), model.now.banner)
    }

    @Test
    fun filterAndScopeSurviveTheEndOfTheProcess() = test {
        box.account("a", "Arbeit")
        val folder = box.folder("a", role = FolderRole.CUSTOM, path = "Rechnungen")
        val saved = SavedStateHandle()
        val model = model(saved)
        model.open(MailScope.Folder(folder.id))
        model.setFilter(MailFilter.STARRED)

        val later = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })).now
        assertEquals(MailScope.Folder(folder.id), later.scope)
        assertEquals(MailFilter.STARRED, later.filter)
        assertEquals("Rechnungen", later.title)
        assertEquals(FolderRole.CUSTOM, later.role)
        assertEquals("Arbeit", later.accountName)
    }

    @Test
    fun everyScopeCanBeSaved() = test {
        box.account("a", "Arbeit")
        val folder = box.folder("a")
        val scopes = listOf(
            MailScope.Folder(folder.id), MailScope.AllOf(FolderRole.ARCHIVE), MailScope.Starred(null), MailScope.Starred("a"),
        )
        for (scope in scopes) {
            val saved = SavedStateHandle()
            model(saved).open(scope)
            assertEquals(scope, model(saved).now.scope)
        }
    }

    @Test
    fun anOpenedFolderIsFetchedAndShowsIt() = test {
        box.account("a", "Arbeit")
        val folder = box.folder("a", syncedAt = null, role = FolderRole.CUSTOM, path = "Rechnungen")
        host.opened = CompletableDeferred()
        val model = model()
        model.open(MailScope.Folder(folder.id))
        assertEquals(listOf("openFolder ${folder.id}"), host.calls)
        assertEquals(setOf("a"), model.now.syncing)
        host.opened.complete(Unit)
        assertTrue(model.now.syncing.isEmpty())
    }

    @Test
    fun openingAllInboxesFetchesThemAndShowsIt() = test {
        box.account("a", "Arbeit")
        box.folder("a", syncedAt = null)
        host.openedAll = CompletableDeferred()
        val model = model()
        assertEquals(listOf(FolderRole.INBOX), host.allOpened)
        assertEquals(setOf("a"), model.now.syncing)
        host.openedAll.complete(Unit)
        assertTrue(model.now.syncing.isEmpty())
    }

    @Test
    fun aDeletedFolderLeadsBackToTheInbox() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        val folder = box.folder("a", role = FolderRole.CUSTOM, path = "Rechnungen")
        val model = model()
        model.open(MailScope.Folder(folder.id))
        db.folderDao().delete(folder.id)
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
    }

    @Test
    fun noOlderMailsHidesTheButtonUntilTheNextSync() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        val model = model()
        assertEquals(Older.READY, model.now.older)
        host.older = CompletableDeferred()
        model.loadOlder()
        model.loadOlder()
        assertEquals(listOf("loadOlder"), host.calls)
        assertEquals(Older.LOADING, model.now.older)
        host.older.complete(OlderResult.NONE_LEFT)
        assertEquals(Older.HIDDEN, model.now.older)
        box.synced("a", SYNCED + 60_000)
        assertEquals(Older.READY, model.now.older)
    }

    @Test
    fun aFailureKeepsTheOlderButton() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        val model = model()
        host.older = CompletableDeferred(OlderResult.FAILED)
        model.loadOlder()
        assertEquals(Older.FAILED, model.now.older)
        host.older = CompletableDeferred(OlderResult.LOADED)
        model.loadOlder()
        assertEquals(listOf("loadOlder", "loadOlder"), host.calls)
        assertEquals(Older.READY, model.now.older)
        host.older = CompletableDeferred(OlderResult.FAILED)
        model.loadOlder()
        box.synced("a", SYNCED + 60_000)
        assertEquals("a later fetch went well", Older.READY, model.now.older)
    }

    @Test
    fun olderMailsAreOfferedUnlessAllAreHere() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        val folder = box.folder("a", onServer = 1)
        box.folder("b", onServer = 0)
        val model = model()
        assertEquals(Older.READY, model.now.older)
        box.mail(folder, "x")
        assertEquals(Older.HIDDEN, model.now.older)
        box.synced("b", SYNCED, onServer = 7)
        assertEquals(Older.READY, model.now.older)
    }

    @Test
    fun aFirstFetchThatGoesOnAfterATimeoutIsStillTheFirst() = test {
        box.account("a", "Arbeit")
        box.folder("a", syncedAt = null)
        host.change { it.copy(failing = setOf("a"), fetching = setOf("a")) }
        val model = model()
        assertEquals(Banner.FirstFetch("Arbeit"), model.now.banner)
        assertEquals(Older.HIDDEN, model.now.older)
        assertEquals(0, model.now.upToDate)
        host.change { it.copy(fetching = emptySet()) }
        assertNull(model.now.banner)
    }

    @Test
    fun onlyARunningFetchIsCalledAFirstFetch() = test {
        box.account("a", "Arbeit")
        box.folder("a", syncedAt = null)
        val model = model()
        assertNull(model.now.firstFetch)
        assertNull(model.now.banner)
        assertTrue(model.now.syncing.isEmpty())
        host.change { it.copy(fetching = setOf("a")) }
        assertEquals("Arbeit", model.now.firstFetch)
    }

    @Test
    fun accountsThatAreNotThereYetAreNotNoAccounts() = test {
        host.change { it.copy(known = setOf("a")) }
        val model = model()
        assertNull(model.state.value)
        box.account("a", "Arbeit")
        assertEquals(setOf("a"), model.now.names.keys)
        host.change { it.copy(known = emptySet()) }
        db.accountDao().accounts().forEach { com.prudii.mail.data.db.AccountMirror(db).delete(it.id) }
        assertTrue(model.now.names.isEmpty())
    }

    @Test
    fun offlineKeepsTheOlderButton() = test {
        box.account("a", "Arbeit")
        box.folder("a")
        val model = model()
        host.older = CompletableDeferred()
        model.loadOlder()
        host.change { it.copy(online = false) }
        host.older.complete(OlderResult.FAILED)
        assertEquals("the network went away on the way", Older.OFFLINE, model.now.older)
        host.calls.clear()
        model.loadOlder()
        assertTrue(host.calls.isEmpty())
        host.change { it.copy(online = true) }
        assertEquals(Older.READY, model.now.older)
    }

    @Test
    fun anotherScopeStartsAnew() = test {
        box.account("a", "Arbeit")
        val folder = box.folder("a")
        val model = model()
        host.older = CompletableDeferred(OlderResult.NONE_LEFT)
        model.loadOlder()
        assertEquals(Older.HIDDEN, model.now.older)
        model.open(MailScope.Folder(folder.id))
        assertEquals(Older.READY, model.now.older)
        model.open(MailScope.Starred(null))
        assertEquals("nothing older to fetch there", Older.HIDDEN, model.now.older)
    }

    @Test
    fun theStarsOfADeletedAccountLeadBackToTheInbox() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        val model = model()
        model.open(MailScope.Starred("b"))
        assertEquals(MailScope.Starred("b"), model.now.scope)
        com.prudii.mail.data.db.AccountMirror(db).delete("b")
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
    }

    @Test
    fun aLateAnswerWaitsForTheNewerNotice() = runTest(StandardTestDispatcher()) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        box.account("a", "Arbeit")
        box.folder("a", role = FolderRole.ARCHIVE, path = "Archive")
        val inbox = box.folder("a")
        val (first, second) = List(2) { box.mail(inbox, "Mail $it") }
        val model = model()
        model.archive(setOf(first))
        advanceUntilIdle()
        val old = model.notice.value as Notice.Moved
        box.arrived(first)
        model.archive(setOf(second))
        model.undo(old)
        advanceUntilIdle()
        val newer = model.notice.value as Notice.Moved
        now += 9_000
        model.hide(newer)
        val late = model.notice.value as Notice.Late
        assertEquals("it has its whole time", 0, model.age(late))
        model.hide(late)
        assertNull(model.notice.value)
    }

    @Test
    fun moveToAFolderCanBeTakenBack() = runTest(StandardTestDispatcher()) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        box.account("a", "Arbeit")
        val inbox = box.folder("a")
        val projects = box.folder("a", role = FolderRole.CUSTOM, path = "Projekte")
        val id = box.mail(inbox, "Mail")
        val model = model()
        assertTrue(model.moveTo(setOf(id), projects.id).await().also { advanceUntilIdle() })
        advanceUntilIdle()
        val moved = model.notice.value as Notice.Moved
        assertEquals(Went.FOLDER, moved.went)
        model.undo(moved)
        advanceUntilIdle()
        assertTrue(db.pendingOpDao().forMail(id).isEmpty())
    }

    @Test
    fun moveToAFolderOfAnotherAccountMovesNothing() = runTest(StandardTestDispatcher()) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        val inbox = box.folder("a")
        val other = box.folder("b", role = FolderRole.CUSTOM, path = "Projekte")
        val id = box.mail(inbox, "Mail")
        val model = model()
        assertFalse(model.moveTo(setOf(id), other.id).await())
        advanceUntilIdle()
        assertNull(model.notice.value)
        assertTrue(db.pendingOpDao().forMail(id).isEmpty())
    }

    @Test
    fun stepOpensTheNextMailOfTheFolder() = runTest(StandardTestDispatcher()) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        box.account("a", "Arbeit")
        val inbox = box.folder("a")
        val (newest, middle, oldest) = List(3) { box.mail(inbox, "Mail $it") }
        val model = model()
        backgroundScope.launch { model.openMail.collect {} }
        model.openMail(middle)
        advanceUntilIdle()
        model.step(older = true)
        advanceUntilIdle()
        assertEquals(oldest, model.openMail.value?.id)
        model.step(older = true)
        advanceUntilIdle()
        assertEquals("nothing below the last one", oldest, model.openMail.value?.id)
        model.step(older = false)
        advanceUntilIdle()
        model.step(older = false)
        advanceUntilIdle()
        assertEquals(newest, model.openMail.value?.id)
    }

    @Test
    fun starring_open_mail_keeps_it_open() = runTest(StandardTestDispatcher()) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        host.change { it.copy(hideStarred = true) }
        box.account("a", "Arbeit")
        val inbox = box.folder("a")
        val (newest, middle, oldest) = List(3) { box.mail(inbox, "Mail $it") }
        val model = model()
        backgroundScope.launch { model.openMail.collect {} }
        model.openMail(middle)
        advanceUntilIdle()
        testActions(db).star(setOf(middle), true)
        advanceUntilIdle()
        assertEquals("still open", middle, model.openMail.value?.id)
        assertTrue(model.openMail.value is OpenMail.Shown)
        model.step(older = true)
        advanceUntilIdle()
        assertEquals(oldest, model.openMail.value?.id)
        model.openMail(middle)
        model.step(older = false)
        advanceUntilIdle()
        assertEquals(newest, model.openMail.value?.id)
    }

    @Test
    fun theDayRollsOverOnResume() = test {
        box.account("a", "Arbeit")
        val model = model()
        assertEquals(LocalDate.of(2027, 1, 15), model.now.today)
        now = at("2027-01-16T00:01")
        model.resumed()
        assertEquals(LocalDate.of(2027, 1, 16), model.now.today)
    }

    private suspend fun TestScope.unreadMail(saved: SavedStateHandle = SavedStateHandle()): Pair<InboxViewModel, Long> {
        box.account("a", "Arbeit")
        val id = box.mail(box.folder("a"), "Kursplan")
        val model = model(saved)
        backgroundScope.launch(dispatcher) { model.openMail.collect {} }
        return model to id
    }

    @Test
    fun openingMarksAsReadOnceEvenOffline() = test {
        host.change { it.copy(online = false) }
        val saved = SavedStateHandle()
        val (model, id) = unreadMail(saved)
        model.openMail(id)
        assertEquals(listOf(true to 1L), box.readOps(id).map { it.value to it.revision.toLong() })
        assertEquals(true, (model.openMail.value as OpenMail.Shown).mail.row.read)

        // Marked as unread while it stays open: neither a change nor a new start takes that back.
        testActions(db).markRead(setOf(id), false)
        model.openMail(id)
        val restored = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        backgroundScope.launch(dispatcher) { restored.openMail.collect {} }
        assertEquals(id, restored.openMail.value?.id)
        assertEquals(listOf(false), box.readOps(id).map { it.value })

        // Opened again, it is read again.
        model.closeMail()
        assertNull(model.openMail.value)
        model.openMail(id)
        assertEquals(listOf(true), box.readOps(id).map { it.value })
    }

    @Test
    fun aReadMailQueuesNothing() = test {
        val (model, id) = unreadMail()
        box.markRead(id)
        model.openMail(id)
        assertTrue(box.readOps(id).isEmpty())
    }

    @Test
    fun aMailThatIsGoneSaysSo() = test {
        val (model, id) = unreadMail()
        model.openMail(id)
        testActions(db).trash(setOf(id))
        box.remove(id)
        assertEquals(OpenMail.Gone(id), model.openMail.value)
    }

    @Test
    fun choose_opens_inbox_of_account() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        box.folder("a")
        val inbox = box.folder("b")
        val model = model()
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
        model.choose("b")
        assertEquals(MailScope.Folder(inbox.id), model.now.scope)
        assertEquals("b", model.now.menu.chosen?.id)
        model.choose(null)
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
        assertNull(model.now.menu.chosen)
    }

    @Test
    fun choose_account_without_inbox_keeps_list() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        box.folder("a")
        box.folder("b", role = FolderRole.SENT, path = "Sent")
        val model = model()
        model.choose("b")
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
        assertEquals("b", model.now.menu.chosen?.id)
    }

    @Test
    fun theChosenAccountIsKeptAndTheInboxForgetsIt() = test {
        box.account("a", "Arbeit")
        box.account("b", "Privat")
        val sent = box.folder("b", role = FolderRole.SENT, path = "Sent")
        val saved = SavedStateHandle()
        val model = model(saved)
        model.choose("b")
        model.open(MailScope.Folder(sent.id))
        assertEquals("b", model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })).now.menu.chosen?.id)
        model.openInbox()
        assertNull(model.now.menu.chosen)
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.now.scope)
    }
}
