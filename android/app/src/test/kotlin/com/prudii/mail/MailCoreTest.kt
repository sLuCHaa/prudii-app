package com.prudii.mail

import android.content.Context
import android.net.ConnectivityManager
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.proto.FakeSyncer
import com.prudii.mail.proto.FetchOutcome
import com.prudii.mail.proto.GMAIL
import com.prudii.mail.proto.IMAP
import com.prudii.mail.proto.OUTLOOK
import com.prudii.mail.proto.PASSWORD
import com.prudii.mail.proto.POP3
import com.prudii.mail.proto.ProtoSync
import com.prudii.mail.proto.MIN
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.SaveResult
import com.prudii.mail.proto.ServerSettings
import com.prudii.mail.sync.SyncTrigger
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
class MailCoreTest : ProtoTestBase() {
    private val db get() = sync.mail.db
    private val scheduler = TestCoroutineScheduler()

    private fun mails(id: String) = runBlocking { db.accountDao().mailCount(id) }

    private fun accountIds() = runBlocking { db.accountDao().accounts().map { it.id }.sorted() }

    private fun timedSync() =
        ProtoSync(app, app.imap, app.pop3, { app.now }, StandardTestDispatcher(scheduler), database = db)

    /** Two fetches: the first one only notes where the inbox stands, the second one loads what came after. */
    private fun accountWithMails(id: String = "a", server: ServerSettings = IMAP) {
        app.imap.since = listOf(1L, 2L, 3L)
        addAccount(id, server)
    }

    @Test
    fun existingAccountsAppear() {
        val json = """[
            {"id":"i","kind":"IMAP","host":"imap.test","port":993,"security":"TLS","user":"anna","mode":"EVERY_15","idle":"UNKNOWN"},
            {"id":"p","kind":"POP3","host":"pop.test","port":995,"security":"TLS","user":"bert","mode":"EVERY_15","idle":"UNKNOWN"},
            {"id":"g","kind":"GMAIL","host":"imap.gmail.com","port":993,"security":"TLS","user":"gerda@gmail.test","mode":"EVERY_15","idle":"UNKNOWN"},
            {"id":"o","kind":"OUTLOOK","host":"outlook.office365.com","port":993,"security":"TLS","user":"olaf@outlook.test","loginId":"login-1","mode":"EVERY_15","idle":"UNKNOWN"}
        ]"""
        addAccount("i", IMAP)
        val prefs = app.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE)
        prefs.edit().putString("accounts", json).commit()
        val before = prefs.getString("accounts", null)

        val next = app.createSync()

        assertEquals(listOf("g", "i", "o", "p"), runBlocking { next.mail.db.accountDao().accounts().map { it.id }.sorted() })
        assertEquals(
            setOf(AccountKind.IMAP, AccountKind.POP3, AccountKind.GMAIL, AccountKind.OUTLOOK),
            runBlocking { next.mail.db.accountDao().accounts().map { it.kind }.toSet() },
        )
        assertEquals("the settings are not touched", before, prefs.getString("accounts", null))
        assertEquals(4, next.currentState().accounts.size)
        assertEquals(ImapAuth.Password(PASSWORD), runBlocking { next.instantConfig("i") }?.auth)
        assertEquals("login-1", next.currentState().accounts.first { it.account.id == "o" }.account.server.loginId)
        assertEquals("anna", next.currentState().accounts.first { it.account.id == "i" }.account.server.user)
    }

    @Test
    fun damagedSettingsKeepMails() {
        accountWithMails()
        assertTrue(mails("a") > 0)
        app.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE).edit().putString("accounts", "{kaputt").commit()

        val next = app.createSync()

        assertTrue(next.currentState().accounts.isEmpty())
        assertEquals(listOf("a"), runBlocking { next.mail.db.accountDao().accounts().map { it.id } })
        assertTrue(runBlocking { next.mail.db.accountDao().mailCount("a") } > 0)
    }

    @Test
    fun actionsBeforeFetch() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        runBlocking {
            db.pendingOpDao().insert(
                PendingOpEntity(
                    accountId = "a", mailId = mail.id, type = OpType.READ, value = true, targetFolderId = null, revision = 1,
                    started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
                ),
            )
        }
        app.imap.calls.clear()

        sync.fetch("a")

        assertEquals("send first, then load", listOf("rw", "ro"), app.imap.calls)
    }

    @Test
    fun aRefusedLoginWhileSendingStopsTheFetch() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        runBlocking {
            db.pendingOpDao().insert(
                PendingOpEntity(
                    accountId = "a", mailId = mail.id, type = OpType.READ, value = true, targetFolderId = null, revision = 1,
                    started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
                ),
            )
        }
        app.imap.onConnect = { throw ImapLoginException() }
        val connections = app.imap.configs.size

        sync.fetch("a")

        assertEquals("no second login for the fetch", connections + 1, app.imap.configs.size)
        assertTrue(account("a").needsLogin)
        assertEquals(FetchOutcome.LoginRejected, account("a").outcome)
    }

    @Test
    fun flushAndFetchNeverOverlap() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        val gate = CompletableDeferred<Unit>()
        app.imap.onConnect = { gate.await() }
        app.imap.mostOpenAtOnce = 0
        val connections = app.imap.configs.size

        sync.fetch("a")
        runBlocking { sync.mail.actions.markRead(setOf(mail.id), true) }
        assertEquals("the fetch is connected, the actions wait for it", connections + 1, app.imap.configs.size)
        gate.complete(Unit)

        assertEquals(connections + 2, app.imap.configs.size)
        assertEquals(1, app.imap.mostOpenAtOnce)
        assertTrue(runBlocking { db.mailDao().byId(mail.id)!!.read })
    }

    @Test
    fun deletedAccountLeavesNothing() {
        accountWithMails()
        assertTrue(mails("a") > 0)
        val gate = CompletableDeferred<Unit>()
        app.imap.answer = { gate.await(); FolderState(1, 12, 11) }

        sync.fetch("a")
        sync.delete("a")
        gate.complete(Unit)

        assertTrue(accountIds().isEmpty())
        assertEquals(0, mails("a"))
        assertEquals(0, runBlocking { db.accountDao().folderCount("a") })
        assertEquals(0, runBlocking { db.accountDao().opCount("a") })
    }

    @Test
    fun outlookAndPop3StillCount() {
        addAccount("p", POP3)
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn("o", OUTLOOK) })

        assertEquals(FetchOutcome.Ok(0), account("p").outcome)
        assertEquals(FetchOutcome.Ok(0), account("o").outcome)
        assertEquals(0, mails("p") + mails("o"))
        assertTrue("Outlook goes over Graph", app.imap.configs.isEmpty())
    }

    @Test
    fun firstFetchContinuesWhileVisible() {
        val timed = unfinishedFirstFetch()
        timed.returnedToApp()
        scheduler.runCurrent()

        timed.fetch("a")
        scheduler.advanceTimeBy(90_001)
        scheduler.runCurrent()
        scheduler.advanceUntilIdle()

        assertEquals(3, mails("a"))
        assertFalse(account("a", timed).fetching)
    }

    @Test
    fun firstFetchStopsInBackground() {
        val timed = unfinishedFirstFetch()
        timed.returnedToApp()
        timed.leftApp()
        scheduler.runCurrent()

        timed.fetch("a")
        scheduler.advanceTimeBy(90_001)
        scheduler.runCurrent()
        scheduler.advanceUntilIdle()

        assertEquals(0, mails("a"))
    }

    @Test
    fun aFirstFetchThatGoesOnIsStillFetching() {
        val timed = unfinishedFirstFetch()
        app.imap.answer = { FolderState(1, 1_001, 1_000) }
        app.imap.since = (1L..1_000L).toList()
        app.imap.onMails = { delay(20_000) }
        timed.returnedToApp()
        scheduler.runCurrent()
        timed.fetch("a")

        // Ten parts of 20 s, more than one fetch may take.
        repeat(18) {
            scheduler.advanceTimeBy(10_000)
            assertTrue("after ${it + 1}0 s", account("a", timed).fetching)
            assertFalse("after ${it + 1}0 s", account("a", timed).outcome == FetchOutcome.TimedOut)
        }
        scheduler.advanceUntilIdle()

        assertEquals(1_000, mails("a"))
        assertFalse(account("a", timed).fetching)
        assertEquals(FetchOutcome.Ok(0), account("a", timed).outcome)
        assertEquals("one run at a time", 1, app.imap.mostOpenAtOnce)
    }

    @Test
    fun aLongFirstFetchLetsTheOthersTakeTheirTurn() {
        app.imap.onConnect = { throw ImapUnavailableException("x") }
        addAccount("a")
        addAccount("b", IMAP.copy(host = "other.test"))
        app.imap.onConnect = {}
        app.imap.answer = { FolderState(1, 2_001, 2_000) }
        app.imap.since = (1L..2_000L).toList()
        app.imap.onMails = { delay(20_000) }
        val timed = timedSync()
        timed.returnedToApp()
        timed.fetch("a")
        scheduler.advanceTimeBy(1)
        timed.fetch("b")

        scheduler.advanceTimeBy(180_000)

        assertTrue("b had a turn", mails("b") > 0)
        assertTrue("a is not finished", mails("a") in 1 until 2_000)
        assertTrue(account("a", timed).fetching && account("b", timed).fetching)
        scheduler.advanceUntilIdle()
        assertEquals(4_000, mails("a") + mails("b"))
    }

    @Test
    fun aFirstFetchThatHangsEndsAndSaysSo() {
        val timed = unfinishedFirstFetch()
        app.imap.onMails = { awaitCancellation() }
        timed.returnedToApp()
        timed.fetch("a")

        scheduler.advanceTimeBy(600_000)

        assertFalse(account("a", timed).fetching)
        assertEquals(FetchOutcome.TimedOut, account("a", timed).outcome)
    }

    @Test
    fun aFirstFetchThatWasCutOffGoesOnWhenTheUserIsBack() {
        val timed = unfinishedFirstFetch()
        timed.returnedToApp()
        scheduler.runCurrent()
        timed.leftApp()
        scheduler.advanceUntilIdle()
        assertEquals(0, mails("a"))

        timed.returnedToApp()
        scheduler.advanceUntilIdle()

        assertEquals(3, mails("a"))
    }

    @Test
    fun aNewLoginEndsTheOldFetch() {
        val timed = unfinishedFirstFetch()
        app.imap.onMails = { awaitCancellation() }
        timed.returnedToApp()
        timed.fetch("a")
        scheduler.advanceTimeBy(100_000)
        assertTrue(account("a", timed).fetching)
        app.imap.onMails = {}
        app.imap.mostOpenAtOnce = 0

        CoroutineScope(Dispatchers.Unconfined).launch { timed.save("a", IMAP, "neues-Wort-0815") }
        scheduler.advanceTimeBy(1_000)

        assertEquals(3, mails("a"))
        assertFalse(account("a", timed).fetching)
        assertEquals(1, app.imap.mostOpenAtOnce)
    }

    /** As after an update that brought a new, empty database. */
    private fun neverFetched(vararg servers: Pair<String, ServerSettings>) {
        app.imap.onConnect = { throw ImapUnavailableException("x") }
        servers.forEach { (id, server) -> addAccount(id, server) }
        app.imap.onConnect = {}
        app.imap.since = listOf(1L, 2L, 3L)
        app.imap.configs.clear()
        app.pop3.configs.clear()
    }

    @Test
    fun openingTheAppFetchesWhatWasNeverFetchedOnce() {
        neverFetched("a" to IMAP, "p" to POP3)

        sync.returnedToApp()
        assertEquals(3, mails("a"))
        assertTrue("POP3 has no list yet", app.pop3.configs.isEmpty())

        sync.leftApp()
        sync.returnedToApp()
        assertEquals(1, app.imap.configs.size)
    }

    @Test
    fun aFirstFetchThatFailsIsNotRepeatedOnEveryReturn() {
        neverFetched("a" to IMAP)
        app.imap.onConnect = { throw ImapUnavailableException("x") }
        repeat(3) { sync.returnedToApp() }
        assertEquals(1, app.imap.configs.size)
    }

    @Test
    fun openingTheAppDoesNotFetchWithoutALogin() {
        app.imap.onConnect = { throw ImapLoginException() }
        addAccount("a")
        assertTrue(account("a").needsLogin)
        val connections = app.imap.configs.size
        sync.returnedToApp()
        assertEquals(connections, app.imap.configs.size)
    }

    @Test
    fun withoutANetworkTheFirstFetchWaitsForTheNextReturn() {
        neverFetched("a" to IMAP)
        val network = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        @Suppress("DEPRECATION")
        val info = app.getSystemService(ConnectivityManager::class.java).activeNetworkInfo
        network.setActiveNetworkInfo(null)
        sync.returnedToApp()
        assertTrue(app.imap.configs.isEmpty())

        network.setActiveNetworkInfo(info)
        sync.returnedToApp()
        assertEquals(3, mails("a"))
    }

    @Test
    fun aScreenDoesNotDoTheWorkOnItsOwnThread() {
        accountWithMails()
        val folder = runBlocking { db.folderDao().folders("a").single() }
        pass(2)
        val timed = timedSync()
        val screen = CoroutineScope(Dispatchers.Unconfined)
        val connections = app.imap.configs.size

        screen.launch { timed.mail.openFolder(folder.id) }
        screen.launch { timed.mail.loadOlder(MailScope.Folder(folder.id)) }
        assertEquals(connections, app.imap.configs.size)

        scheduler.advanceUntilIdle()
        assertEquals(connections + 2, app.imap.configs.size)
    }

    @Test
    fun aRefusedOldLoginWhileSendingIsNotTold() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        var once = true
        app.imap.onConnect = {
            if (once) {
                once = false
                sync.save("a", IMAP, "neues-Wort-0815")
                throw ImapLoginException()
            }
        }

        runBlocking { sync.mail.actions.markRead(setOf(mail.id), true) }

        assertFalse(account("a").needsLogin)
        assertFalse(account("a").outcome == FetchOutcome.LoginRejected)
    }

    /** The account exists; its next fetch notes the inbox, then hangs while loading the window, once. */
    private fun unfinishedFirstFetch(): ProtoSync {
        app.imap.onConnect = { throw ImapUnavailableException("x") }
        addAccount("a")
        app.imap.onConnect = {}
        app.imap.answer = { FolderState(1, 10, 9) }
        app.imap.since = listOf(1, 2, 3)
        var hung = false
        app.imap.onMails = {
            if (!hung) {
                hung = true
                awaitCancellation()
            }
        }
        return timedSync()
    }

    @Test
    fun openingAFolderFetchesItOnlyWhenItIsOld() {
        accountWithMails()
        val folder = runBlocking { db.folderDao().folders("a").single() }
        val connections = app.imap.configs.size

        runBlocking { sync.mail.openFolder(folder.id) }
        assertEquals("fresh", connections, app.imap.configs.size)

        pass(2)
        runBlocking { sync.mail.openFolder(folder.id) }
        assertEquals(connections + 1, app.imap.configs.size)
    }

    @Test
    fun aRefusedLoginOfAnOldPasswordDoesNotPauseTheNewOne() {
        accountWithMails()
        val folder = runBlocking { db.folderDao().folders("a").single() }
        pass(2)
        var once = true
        app.imap.onConnect = {
            if (once) {
                once = false
                // The user saves a new password while the old one is refused.
                sync.save("a", IMAP, "neues-Wort-0815")
                throw ImapLoginException()
            }
        }

        runBlocking { sync.mail.openFolder(folder.id) }

        assertFalse("the refusal was about the old password", account("a").needsLogin)
        assertFalse("and is not told either", account("a").outcome == FetchOutcome.LoginRejected)
    }

    @Test
    fun aFolderIsNotOpenedOnAnAccountThatNeedsALogin() {
        accountWithMails()
        val folder = runBlocking { db.folderDao().folders("a").single() }
        app.imap.onConnect = { throw ImapLoginException() }
        sync.fetch("a")
        assertTrue(account("a").needsLogin)
        val connections = app.imap.configs.size
        pass(2)

        runBlocking { sync.mail.openFolder(folder.id) }
        assertEquals(OlderResult.FAILED, runBlocking { sync.mail.loadOlder(MailScope.Folder(folder.id)) })

        assertEquals(connections, app.imap.configs.size)
    }

    /** The real app, with [fake] doing the syncing in place of IMAP. Everything runs at once. */
    private fun fakeSync(fake: FakeSyncer) = ProtoSync(
        app, app.imap, app.pop3, { app.now }, Executor { it.run() }.asCoroutineDispatcher(),
        database = db, syncers = { fake },
    )

    @Test
    fun olderNeedsLogin() {
        addAccount("a")
        val folder = runBlocking { db.folderDao().folders("a").single() }
        val fake = FakeSyncer().apply { onOlder = { _, _ -> OlderResult.NEEDS_LOGIN } }
        val timed = fakeSync(fake)

        assertEquals("the screen shows a failure", OlderResult.FAILED, runBlocking { timed.mail.loadOlder(MailScope.Folder(folder.id)) })

        assertTrue(account("a", timed).needsLogin)
        assertEquals(FetchOutcome.LoginRejected, account("a", timed).outcome)
    }

    @Test
    fun olderNeedsLoginOfAnOldLoginIsNotTold() {
        addAccount("a")
        val folder = runBlocking { db.folderDao().folders("a").single() }
        val fake = FakeSyncer()
        val timed = fakeSync(fake)
        fake.onOlder = { _, _ ->
            timed.save("a", IMAP, "neues-Wort-0815")
            OlderResult.NEEDS_LOGIN
        }

        runBlocking { timed.mail.loadOlder(MailScope.Folder(folder.id)) }

        assertFalse("the refusal was about the old password", account("a", timed).needsLogin)
        assertFalse(account("a", timed).outcome == FetchOutcome.LoginRejected)
    }

    @Test
    fun olderAcrossAccounts() {
        addAccount("a")
        addAccount("b", IMAP.copy(host = "other.test"))
        val fake = FakeSyncer()
        val timed = fakeSync(fake)
        fun all() = runBlocking { timed.mail.loadOlder(MailScope.AllOf(FolderRole.INBOX)) }

        assertEquals("none has more", OlderResult.NONE_LEFT, all())

        fake.onOlder = { id, _ -> if (id == "a") OlderResult.NEEDS_LOGIN else OlderResult.NONE_LEFT }
        assertEquals("one needs a login, the other has none", OlderResult.FAILED, all())

        assertEquals("a was asked, and its refusal counted", listOf("a", "b"), fake.olders.takeLast(2))
        assertTrue(account("a", timed).needsLogin)

        // A new login, so that the guard does not hide a second refusal.
        assertEquals(SaveResult.SAVED, runBlocking { timed.save("a", IMAP, "neues-Wort-0815") })
        assertFalse(account("a", timed).needsLogin)
        fake.olders.clear()
        fake.onOlder = { id, _ -> if (id == "a") OlderResult.NEEDS_LOGIN else OlderResult.LOADED }
        assertEquals("one needs a login, the other loaded", OlderResult.LOADED, all())
        assertEquals("a was asked again", listOf("a", "b"), fake.olders)
    }

    @Test
    fun openFolderSkipsAnAccountOnHold() {
        addAccount("a")
        val folder = runBlocking { db.folderDao().folders("a").single() }
        pass(2)
        val fake = FakeSyncer().apply { onSync = { SyncResult.RetryLater(app.now + 30 * MIN) } }
        val timed = fakeSync(fake)
        timed.fetch("a")

        runBlocking { timed.mail.openFolder(folder.id) }
        assertTrue("held", fake.folders.isEmpty())

        pass(31)
        runBlocking { timed.mail.openFolder(folder.id) }
        assertEquals("the hold is over", listOf("a"), fake.folders.map { it.first })
    }

    @Test
    fun openAllFetchesEach() {
        addAccount("a")
        addAccount("b", IMAP.copy(host = "b.test"))
        addAccount("c", IMAP.copy(host = "c.test"))
        pass(2)
        // Fetched a moment ago.
        addAccount("d", IMAP.copy(host = "d.test"))
        val fake = FakeSyncer().apply {
            onSync = { id ->
                when (id) {
                    "b" -> SyncResult.NeedsLogin
                    "c" -> SyncResult.RetryLater(app.now + 30 * MIN)
                    else -> SyncResult.Ok(0)
                }
            }
        }
        val timed = fakeSync(fake)
        timed.fetch("b")
        timed.fetch("c")
        assertTrue(account("b", timed).needsLogin)

        runBlocking { timed.mail.openAll(FolderRole.INBOX) }

        assertEquals("only the one that is old, has a login and is not held", listOf("a"), fake.folders.map { it.first })
    }

    private fun olderInAll() = runBlocking { sync.mail.loadOlder(MailScope.AllOf(FolderRole.INBOX)) }

    @Test
    fun olderMailsOfSeveralAccountsHaveOneAnswer() {
        addAccount("a")
        addAccount("b", IMAP.copy(host = "other.test"))
        assertEquals(OlderResult.NONE_LEFT, olderInAll())

        app.imap.onConnect = { if (it.host == "other.test") throw ImapUnavailableException("x") }
        assertEquals("one failed, the other has none", OlderResult.FAILED, olderInAll())
        app.imap.onConnect = { if (it.host != "other.test") throw ImapUnavailableException("x") }
        assertEquals("the other way round", OlderResult.FAILED, olderInAll())

        app.imap.older = listOf(1L)
        assertEquals("some came", OlderResult.LOADED, olderInAll())
    }

    @Test
    fun aRefusedLoginWhileLoadingOlderMailsPausesTheAccount() {
        accountWithMails()
        app.imap.onConnect = { throw ImapLoginException() }
        assertEquals(OlderResult.FAILED, olderInAll())
        assertTrue(account("a").needsLogin)
        assertEquals(FetchOutcome.LoginRejected, account("a").outcome)
    }

    @Test
    fun pauseHoldsAccount() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        val until = app.now + 5_000
        val remote = FakeRemote { com.prudii.mail.mail.ActionResult.Pause(until) }
        val next = ProtoSync(
            app, app.imap, app.pop3, { app.now }, Executor { it.run() }.asCoroutineDispatcher(),
            database = db, actions = { remote },
        )
        runBlocking {
            db.pendingOpDao().insert(
                PendingOpEntity(
                    accountId = "a", mailId = mail.id, type = OpType.READ, value = true, targetFolderId = null, revision = 1,
                    started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = 0, createdAt = 0,
                ),
            )
        }
        app.imap.calls.clear()
        next.fetch("a")
        assertEquals("the first one asks for a break", 1, remote.calls)
        assertTrue("no fetch after the break was asked for", app.imap.calls.isEmpty())
        assertEquals(FetchOutcome.Waiting, account("a", next).outcome)
        val pauses = com.prudii.mail.sync.SyncPauseStore(app) { app.now }
        assertTrue("the result is RetryLater(until)", pauses.isOnHold("a", until - 1))
        assertFalse(pauses.isOnHold("a", until))

        runBlocking { next.mail.actions.markRead(setOf(mail.id), false) }
        next.fetch("a")
        assertEquals("nothing is sent in the break", 1, remote.calls)
        assertTrue("nothing is fetched in the break", app.imap.calls.isEmpty())

        app.now = until
        runBlocking { next.mail.actions.markRead(setOf(mail.id), true) }
        assertEquals("after the break it goes on", 2, remote.calls)
    }

    @Test
    fun aServerChangeSendsNothingToTheNewServer() {
        accountWithMails()
        val mail = runBlocking { db.mailDao().inRange(db.folderDao().folders("a").single().id, 0, Long.MAX_VALUE).first() }
        val gate = CompletableDeferred<Unit>()
        var first = true
        app.imap.onConnect = { if (first) { first = false; gate.await() } }
        sync.fetch("a")
        // The action is due; its flush waits for the fetch to let go.
        runBlocking { sync.mail.actions.markRead(setOf(mail.id), true) }
        app.imap.writesTo.clear()
        app.imap.since = emptyList()

        assertEquals(SaveResult.SAVED, save("a", IMAP.copy(host = "other.test")))

        assertTrue("an action with a UID of the old server", app.imap.writesTo.none { it == "other.test" })
        assertEquals(0, mails("a"))
    }
}
