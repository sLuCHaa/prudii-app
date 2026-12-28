package com.prudii.mail

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.prudii.mail.account.*
import com.prudii.mail.account.FetchCount
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3UnavailableException
import com.prudii.mail.proto.*
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.sync.SyncBurstService
import com.prudii.mail.sync.SyncTrigger
import com.prudii.mail.ui.SyncEnd
import com.prudii.mail.ui.SyncRun
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
class AppSyncTest : ProtoTestBase() {
    private val dataFiles: List<File>
        get() = app.dataDir.walkTopDown().filter { it.isFile }.toList()

    private fun secret(id: String) =
        app.getSharedPreferences("credentials", Context.MODE_PRIVATE).getString(id, null)

    @Test
    fun savingFetchesWithTheProbeOfTheKind() {
        addAccount("i", IMAP)
        addAccount("p", POP3.copy(port = 110, security = MailSecurity.STARTTLS))

        val imap = app.imap.configs.single()
        assertEquals("imap.test", imap.host)
        assertEquals(993, imap.port)
        assertEquals("anna", imap.user)
        assertEquals(ImapAuth.Password(PASSWORD), imap.auth)
        val pop3 = app.pop3.configs.single()
        assertEquals(110, pop3.port)
        assertEquals(MailSecurity.STARTTLS, pop3.security)
        assertEquals(PASSWORD, pop3.password)
        assertEquals(FetchOutcome.Ok(0), account("i").outcome)
        assertEquals(FetchOutcome.Ok(0), account("p").outcome)
    }

    @Test
    fun aNewProcessKnowsAccountsAndPasswords() {
        addAccount("a")
        val next = app.createSync()
        next.fetch("a")

        assertEquals(ImapAuth.Password(PASSWORD), app.imap.configs.last().auth)
        assertEquals(FetchOutcome.Ok(0), account("a", next).outcome)
    }

    @Test
    fun fetchNowWorksForManualAccounts() {
        addAccount("a")
        sync.setMode("a", SyncMode.MANUAL)
        app.imap.answer = { FolderState(1, 7, 6) }
        pass(1)
        sync.fetch("a")

        assertEquals(2, app.imap.configs.size)
        assertEquals(FetchOutcome.Ok(2), account("a").outcome)
        assertEquals(app.now, account("a").account.lastRunAt)
        assertEquals("with the probe after saving", SyncRun(ended = 2, arrived = 2, last = SyncEnd.OK), account("a").run)
    }

    @Test
    fun whatAFetchTellsTheLine() {
        val on = FetchCount(active = 1)
        assertEquals(FetchCount(0, 1, 3, SyncEnd.OK), on.after(FetchOutcome.Ok(3)))
        assertEquals(FetchCount(0, 1, 0, SyncEnd.TROUBLE), on.after(FetchOutcome.TimedOut))
        assertEquals(FetchCount(0, 1, 0, SyncEnd.TROUBLE), on.after(FetchOutcome.LoginRejected))
        assertEquals("the server asked to wait", FetchCount(0, 1, 0, SyncEnd.NOTHING), on.after(FetchOutcome.Waiting))
        assertEquals("cancelled", FetchCount(0, 1, 0, SyncEnd.NOTHING), on.after(null))
        assertEquals("nobody asked", SyncRun(running = true), syncRun(on, asked = false))
        assertEquals("asked, not started yet", SyncRun(running = true, asked = true), syncRun(null, asked = true))
    }

    @Test
    fun aSecondTapDoesNotFetchTwice() {
        addAccount("a")
        val gate = CompletableDeferred<FolderState>()
        app.imap.answer = { gate.await() }
        sync.fetch("a")
        sync.fetch("a")
        assertTrue(account("a").fetching)
        gate.complete(FolderState(1, 5, 4))

        assertFalse(account("a").fetching)
        assertEquals(2, app.imap.configs.size)
    }

    private val loginNotes
        get() = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .filter { it.tag?.startsWith("login:") == true }

    @Test
    fun aRejectionIsAnnouncedOnce() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        sync.fetch("a")
        sync.fetch("a")
        assertEquals(listOf("login:a"), loginNotes.map { it.tag })

        // New process: the refusal is remembered.
        val next = app.createSync()
        next.fetch("a")
        assertEquals(1, loginNotes.size)
    }

    @Test
    fun theNoteGoesWhenSignedInOrDeletedAndComesBack() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        addAccount("b")
        assertEquals(setOf("login:a", "login:b"), loginNotes.map { it.tag }.toSet())

        app.imap.answer = { FolderState(1, 5, 4) }
        assertEquals(SaveResult.SAVED, save("a", password = "neu"))
        assertEquals(listOf("login:b"), loginNotes.map { it.tag })
        sync.delete("b")
        assertEquals(0, loginNotes.size)

        app.imap.answer = { throw ImapLoginException() }
        sync.fetch("a")
        assertEquals(listOf("login:a"), loginNotes.map { it.tag })
    }

    @Test
    fun tappingTheNoteOpensTheAccounts() {
        for (id in listOf("a", "unknown")) {
            val intent = android.content.Intent(app, MainActivity::class.java).putExtra(EXTRA_OPEN_ACCOUNT, id)
            val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
            val screens = androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java]
            assertEquals("$id: the overview of the settings", Screen.Settings(null), screens.shown.value)
        }
        val plain = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertFalse(androidx.lifecycle.ViewModelProvider(plain)[MainViewModel::class.java].shown.value is Screen.Settings)
    }

    @Test
    fun aRunningAppOpensTheAccountsOnANewIntent() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screens = androidx.lifecycle.ViewModelProvider(controller.get())[MainViewModel::class.java]
        assertFalse(screens.shown.value is Screen.Settings)
        controller.newIntent(android.content.Intent(app, MainActivity::class.java).putExtra(EXTRA_OPEN_ACCOUNT, "a"))
        assertEquals(Screen.Settings(null), screens.shown.value)
    }

    @Test
    fun aRejectedLoginPausesUntilTheAccountIsSavedAgain() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        assertTrue(account("a").needsLogin)
        assertEquals(FetchOutcome.LoginRejected, account("a").outcome)
        sync.fetch("a")
        assertEquals("no second try with a rejected login", 1, app.imap.configs.size)
        assertEquals(FetchOutcome.LoginRejected, account("a").outcome)

        app.imap.answer = { FolderState(1, 5, 4) }
        assertEquals(SaveResult.SAVED, save("a", password = "neu"))
        assertFalse(account("a").needsLogin)
        assertEquals(ImapAuth.Password("neu"), app.imap.configs.last().auth)
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
    }

    @Test
    fun failuresTellTheirReason() {
        app.imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        addAccount("i", IMAP)
        app.pop3.answer = { throw Pop3UnavailableException("x", ConnectionTrouble.NO_ENCRYPTION) }
        addAccount("p", POP3)

        assertEquals(FetchOutcome.Failed(ConnectionTrouble.UNREACHABLE), account("i").outcome)
        assertEquals(FetchOutcome.Failed(ConnectionTrouble.NO_ENCRYPTION), account("p").outcome)
    }

    @Test
    fun theFailedFetchMessageGoesAwayWithTheNextGoodFetch() {
        app.imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        addAccount("i", IMAP)
        assertTrue(account("i").outcome.isTrouble)

        app.imap.answer = { FolderState(1, 5, 4) }
        sync.fetch("i")
        assertFalse(account("i").outcome.isTrouble)
    }

    private val scheduler = TestCoroutineScheduler()

    /** Runs on virtual time, for time limits. */
    private fun timedSync() =
        AppSync(app, app.imap, app.pop3, { app.now }, StandardTestDispatcher(scheduler), database = sync.mail.db)

    @Test
    fun aFetchByHandThatHangsTellsThatItTookTooLong() {
        addAccount("a")
        val timed = timedSync()
        app.imap.answer = { awaitCancellation() }
        timed.fetch("a")
        scheduler.advanceTimeBy(90_001)
        scheduler.runCurrent()
        assertEquals(FetchOutcome.TimedOut, account("a", timed).outcome)
        assertFalse(account("a", timed).fetching)
    }

    @Test
    fun aFetchByHandThatNeverGetsItsTurnTellsIt() {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "bea"))
        val timed = timedSync()
        app.imap.answer = { awaitCancellation() }
        val other = CoroutineScope(StandardTestDispatcher(scheduler)).launch {
            timed.core.runner.runAccounts(setOf("b"), SyncTrigger.ALARM)
        }
        scheduler.runCurrent()
        timed.fetch("a")
        scheduler.advanceTimeBy(90_001)
        scheduler.runCurrent()
        assertEquals("only b was asked", 3, app.imap.configs.size)
        assertEquals(FetchOutcome.TimedOut, account("a", timed).outcome)
        other.cancel()
    }

    @Test
    fun aCancelledFetchKeepsTheLastOutcome() {
        addAccount("a")
        app.imap.answer = { awaitCancellation() }
        val run = CoroutineScope(Dispatchers.Unconfined).launch {
            sync.core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        }
        assertEquals(2, app.imap.configs.size)
        run.cancel()
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
    }

    @Test
    fun aRunStoppedByAndroidTookTooLong() {
        addAccount("a")
        pass(16)
        app.imap.answer = { awaitCancellation() }
        val service = Robolectric.buildService(SyncBurstService::class.java).create().startCommand(0, 1)
        assertEquals(2, app.imap.configs.size)
        service.get().onTimeout(1)
        assertEquals(FetchOutcome.TimedOut, account("a").outcome)
    }

    @Test
    fun aFetchByHandRunsInsideAShortService() {
        addAccount("a")
        while (shadowOf(app).nextStartedService != null) Unit
        app.imap.answer = { awaitCancellation() }
        sync.fetch("a")
        val starts = generateSequence { shadowOf(app).nextStartedService }.toList()
        assertTrue(starts.any { it.component?.className == SyncBurstService::class.java.name && it.action != null })
    }

    @Test
    fun aServerThatWantsABreakIsNotAskedAgainByHand() {
        app.pop3.answer = { Pop3Listing.InUse }
        addAccount("p", POP3)
        assertEquals(FetchOutcome.Waiting, account("p").outcome)
        sync.fetch("p")

        assertEquals(1, app.pop3.configs.size)
        assertEquals(FetchOutcome.Waiting, account("p").outcome)
    }

    private fun transport(type: Int) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(type)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    @Test
    fun openingTheAppKeepsToWifiOnlyButPullingDoesNot() {
        addAccount("a")
        sync.setWifiOnly("a", true)
        val before = app.imap.configs.size
        val outcome = account("a").outcome
        transport(NetworkCapabilities.TRANSPORT_CELLULAR)

        sync.enteredApp()
        assertEquals("nothing is fetched on mobile data", before, app.imap.configs.size)
        assertEquals(setOf("a"), sync.waitingForWifi())
        assertFalse("the display does not hang", account("a").fetching)
        assertEquals("and shows no trouble", outcome, account("a").outcome)

        sync.fetch("a")
        assertTrue("pulling to refresh ignores the setting", app.imap.configs.size > before)

        transport(NetworkCapabilities.TRANSPORT_WIFI)
        sync.stoppedApp(changingConfiguration = false)
        pass(1)
        val onMobile = app.imap.configs.size
        sync.enteredApp()
        assertTrue("on Wi-Fi it goes at once", app.imap.configs.size > onMobile)
    }

    @Test
    fun anEmptyPasswordKeepsTheStoredOneOnlyForTheSameMailbox() {
        assertEquals(SaveResult.PASSWORD_NEEDED, save("a", password = ""))
        assertTrue(sync.currentState().accounts.isEmpty())
        addAccount("a")

        assertEquals(SaveResult.SAVED, save("a", IMAP.copy(port = 1993), password = ""))
        assertEquals(1993, app.imap.configs.last().port)
        assertEquals(ImapAuth.Password(PASSWORD), app.imap.configs.last().auth)
        for (moved in listOf(IMAP.copy(host = "evil.test"), IMAP.copy(user = "eva"))) {
            assertEquals(SaveResult.PASSWORD_NEEDED, save("a", moved, password = ""))
        }
        assertEquals("imap.test", account("a").account.server.host)
        assertEquals(2, app.imap.configs.size)
    }

    private fun storedMails(id: String) = runBlocking { sync.mail.db.accountDao().mailCount(id) }

    /** A mail of the old server with an action that waits for later. */
    private fun withWaitingAction(id: String): Long {
        app.imap.since = listOf(1L, 2L)
        addAccount(id)
        assertTrue(storedMails(id) > 0)
        val db = sync.mail.db
        val folder = runBlocking { db.folderDao().folders(id).single() }
        val mail = runBlocking { db.mailDao().inRange(folder.id, 0, Long.MAX_VALUE).first() }
        return runBlocking {
            db.pendingOpDao().insert(
                PendingOpEntity(
                    accountId = id, mailId = mail.id, type = OpType.READ, value = true, targetFolderId = null, revision = 1,
                    started = false, attempts = 0, state = OpState.WAITING, reason = null, notBefore = Long.MAX_VALUE,
                    createdAt = 0,
                ),
            )
        }
    }

    @Test
    fun aNewServerForgetsTheMailOfTheOldOne() {
        val op = withWaitingAction("a")
        app.imap.since = emptyList()

        assertEquals(SaveResult.SAVED, save("a", IMAP.copy(host = "other.test")))

        val db = sync.mail.db
        assertEquals("the mail of the old server is gone", 0, storedMails("a"))
        assertEquals("the account stays", listOf("a"), runBlocking { db.accountDao().accounts().map { it.id } })
        val kept = runBlocking { db.pendingOpDao().byId(op) }!!
        assertEquals("a waiting action is never deleted", OpState.FAILED, kept.state)
        assertEquals(OpReason.NOT_FOUND, kept.reason)
    }

    @Test
    fun theSameServerKeepsItsMail() {
        val op = withWaitingAction("a")

        assertEquals(SaveResult.SAVED, save("a", IMAP.copy(port = 1993), password = ""))

        assertTrue(storedMails("a") > 0)
        assertEquals(OpState.WAITING, runBlocking { sync.mail.db.pendingOpDao().byId(op) }!!.state)
    }

    @Test
    fun aSaveThatChangesNothingKeepsTheMail() {
        withWaitingAction("a")
        val moved = IMAP.copy(host = "other.test")
        FakeAndroidKeyStore.broken = true
        assertEquals(SaveResult.FAILED, save("a", moved))
        FakeAndroidKeyStore.broken = false
        assertEquals(SaveResult.PASSWORD_NEEDED, save("a", moved, password = ""))
        assertTrue("nothing changed, nothing goes", storedMails("a") > 0)

        app.imap.since = emptyList()
        assertEquals(SaveResult.SAVED, save("a", moved))
        assertEquals(0, storedMails("a"))
    }

    @Test
    fun aFetchOfTheOldServerLeavesNothingBehind() {
        addAccount("a")
        val gate = CompletableDeferred<FolderState>()
        app.imap.answer = { gate.await() }
        sync.fetch("a")
        sync.delete("a")
        gate.complete(FolderState(1, 90, 89))
        assertTrue(sync.currentState().accounts.isEmpty())

        app.imap.answer = { FolderState(1, 95, 94) }
        addAccount("a")
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
    }

    @Test
    fun removingWhileFetchingEndsTheFetchAndKeepsTheOthers() {
        addAccount("a")
        addAccount("b")
        app.imap.answer = { awaitCancellation() }
        sync.fetch("a")
        assertTrue(account("a").fetching)
        sync.delete("a")

        assertEquals(listOf("b"), sync.currentState().accounts.map { it.account.id })
        assertEquals(0, storedMails("a"))
        assertFalse(sync.currentState().accounts.any { it.fetching })
    }

    @Test
    fun lookRuleAndWaitingActionsOfAnAccount() {
        val action = withWaitingAction("a")
        assertTrue(action > 0)
        assertEquals(1, runBlocking { sync.waitingActions("a") })
        sync.setLook("a", "Zuhause", 0xFFEC4899.toInt())
        sync.setPop3Rule("a", Pop3Rule(Pop3Keep.AFTER_FETCH))

        val stored = account("a").account
        assertEquals("Zuhause", stored.title)
        assertEquals(0xFFEC4899.toInt(), stored.color)
        assertEquals(Pop3Rule(Pop3Keep.AFTER_FETCH), stored.server.pop3Rule)
    }

    @Test
    fun deletingRemovesSecretPauseAndSchedule() {
        exempt(true)
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        sync.setMode("a", SyncMode.EVERY_5)
        assertTrue(secret("a") != null)
        sync.delete("a")

        assertNull(secret("a"))
        assertFalse(sync.core.pauses.needsLogin("a"))
        assertTrue(alarmTimes.isEmpty())
        assertTrue(sync.currentState().accounts.isEmpty())
        assertTrue(app.createSync().currentState().accounts.isEmpty())
    }

    @Test
    fun aLostKeyAsksForTheLogin() {
        addAccount("a")
        FakeAndroidKeyStore.loseKeys()
        sync.fetch("a")
        assertEquals(FetchOutcome.PasswordMissing, account("a").outcome)
        assertTrue(account("a").needsLogin)
        assertEquals(SaveResult.PASSWORD_NEEDED, save("a", password = ""))

        addAccount("a")
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
    }

    @Test
    fun aBusyKeystoreDoesNotPauseTheAccount() {
        addAccount("a")
        pass(16)
        FakeAndroidKeyStore.broken = true
        val results = runBlocking { sync.core.runner.runDue(SyncTrigger.ALARM) }
        assertEquals(mapOf("a" to SyncResult.Failed), results)
        assertFalse(account("a").needsLogin)
        assertEquals(FetchOutcome.PasswordUnavailable, account("a").outcome)

        FakeAndroidKeyStore.broken = false
        pass(16)
        runBlocking { sync.core.runner.runDue(SyncTrigger.ALARM) }
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
        assertEquals(ImapAuth.Password(PASSWORD), app.imap.configs.last().auth)
    }

    @Test
    fun aBusyKeystoreOnSaveChangesNothing() {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "bea"))
        FakeAndroidKeyStore.broken = true
        assertEquals(SaveResult.FAILED, save("a", password = "neu"))
        assertEquals(SaveResult.FAILED, save("a", IMAP.copy(host = "other.test"), password = "neu"))
        assertEquals(SaveResult.FAILED, save("a", IMAP.copy(port = 1993), password = ""))
        assertEquals(SaveResult.FAILED, save("c"))
        assertEquals(listOf("a", "b"), sync.currentState().accounts.map { it.account.id })

        FakeAndroidKeyStore.broken = false
        for (id in listOf("a", "b")) {
            sync.fetch(id)
            assertEquals(FetchOutcome.Ok(0), account(id).outcome)
            assertEquals(IMAP.host, app.imap.configs.last().host)
            assertEquals(993, app.imap.configs.last().port)
            assertEquals(ImapAuth.Password(PASSWORD), app.imap.configs.last().auth)
        }
    }

    @Test
    fun savingReplacesAFetchWithTheOldPassword() {
        addAccount("a")
        val gate = CompletableDeferred<FolderState>()
        app.imap.answer = { gate.await() }
        sync.fetch("a")
        app.imap.answer = { FolderState(1, 5, 4) }
        assertEquals(SaveResult.SAVED, save("a", password = "neu"))

        assertEquals(3, app.imap.configs.size)
        assertEquals(ImapAuth.Password("neu"), app.imap.configs.last().auth)
        gate.completeExceptionally(ImapLoginException())
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
        assertFalse(account("a").needsLogin)
        assertFalse(account("a").fetching)
    }

    @Test
    fun aRejectionOfTheOldPasswordIsNotShownForTheNewOne() {
        addAccount("a")
        val oldLogin = CompletableDeferred<FolderState>()
        app.imap.answer = { oldLogin.await() }
        // A background run, which saving does not cancel.
        CoroutineScope(Dispatchers.Unconfined).launch {
            sync.core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM)
        }
        val newLogin = CompletableDeferred<FolderState>()
        app.imap.answer = { newLogin.await() }
        assertEquals(SaveResult.SAVED, save("a", password = "neu"))
        oldLogin.completeExceptionally(ImapLoginException())

        assertNull(account("a").outcome)
        assertFalse(account("a").needsLogin)
        assertTrue(account("a").fetching)
        assertEquals(ImapAuth.Password("neu"), app.imap.configs.last().auth)
        newLogin.complete(FolderState(1, 5, 4))
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)
        assertFalse(account("a").fetching)
    }

    @Test
    fun thePowerSaveBroadcastPlansAgain() {
        exempt(true)
        addAccount("a")
        sync.setMode("a", SyncMode.EVERY_5)
        assertEquals(1, alarmTimes.size)
        sync.core.settings.slowerInPowerSave = true

        val power = shadowOf(app.getSystemService(android.os.PowerManager::class.java))
        power.setIsPowerSaveMode(true)
        app.sendBroadcast(android.content.Intent(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("no short pace in power save", alarmTimes.isEmpty())
        assertEquals(SlowReason.POWER_SAVE, account("a").slower)

        power.setIsPowerSaveMode(false)
        app.sendBroadcast(android.content.Intent(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, alarmTimes.size)
    }

    @Test
    fun changesArePlannedAtOnce() {
        exempt(true)
        addAccount("a")
        assertTrue(alarmTimes.isEmpty())
        sync.setMode("a", SyncMode.EVERY_5)
        assertEquals(1, alarmTimes.size)
        sync.setMode("a", SyncMode.MANUAL)
        assertTrue(alarmTimes.isEmpty())
    }

    @Test
    fun aNewProcessPlansAgain() {
        exempt(true)
        addAccount("a")
        sync.setMode("a", SyncMode.EVERY_5)
        exempt(false)
        sync.returnedToApp()
        assertTrue(alarmTimes.isEmpty())
        assertEquals(SlowReason.NEEDS_BATTERY_ACCESS, account("a").slower)

        exempt(true)
        app.onCreate()
        assertEquals(1, alarmTimes.size)
    }

    @Test
    fun aGapIsNoticedAndStaysUntilConfirmed() {
        addAccount("a")
        pass(59)
        sync.returnedToApp()
        assertFalse(sync.currentState().paused)
        pass(2)
        sync.returnedToApp()
        assertTrue(sync.currentState().paused)
        sync.fetch("a")
        assertTrue("a run must not hide it", app.createSync().currentState().paused)

        sync.samsungStepDone()
        assertFalse(sync.currentState().paused)
        sync.returnedToApp()
        assertFalse(sync.currentState().paused)
    }

    @Test
    fun aGapTellsFromWhenToWhen() {
        addAccount("a")
        val lastFetch = app.now
        assertNull(sync.currentState().pause)
        pass(61)
        sync.returnedToApp()
        assertEquals(lastFetch..app.now, sync.currentState().pause)
        pass(1)
        assertEquals("kept", lastFetch..app.now - 60_000, app.createSync().currentState().pause)
        sync.samsungStepDone()
        assertNull(sync.currentState().pause)
    }

    @Test
    fun aConfirmedGapIsNotReportedAgainWithoutANewOne() {
        app.imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        addAccount("a")
        pass(120)
        sync.returnedToApp()
        sync.samsungStepDone()
        pass(10)
        sync.returnedToApp()
        assertFalse(sync.currentState().paused)
        pass(61)
        sync.returnedToApp()
        assertTrue(sync.currentState().paused)
    }

    @Test
    fun theGapIsNoticedWhenTheProcessStarts() {
        addAccount("a")
        pass(61)
        app.onCreate()

        assertTrue(sync.currentState().paused)
    }

    @Test
    fun manualAccountsAreNeverPaused() {
        addAccount("a")
        sync.setMode("a", SyncMode.MANUAL)
        pass(24 * 60)
        sync.returnedToApp()
        assertFalse(sync.currentState().paused)
        sync.setMode("a", SyncMode.EVERY_15)
        sync.returnedToApp()
        assertFalse("time as a manual account does not count", sync.currentState().paused)
    }

    @Test
    fun timeWhileTheDeviceWasOffIsNoPause() {
        addAccount("a")
        pass(30 * 24 * 60, deviceOn = false)
        sync.returnedToApp()
        assertFalse(sync.currentState().paused)
    }

    @Test
    fun noTokenLeavesTheMemory() {
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn("g", GMAIL) })
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn("o", OUTLOOK) })
        sync.fetch("g")
        sync.fetch("o")
        assertTrue("both fetches used the token", app.graph.tokens.isNotEmpty() && app.imap.configs.isNotEmpty())
        val csv = runBlocking { sync.exportLog() }.readText()

        assertFalse(FAKE_TOKEN in csv)
        for (word in listOf(GMAIL_USER, OUTLOOK_USER)) assertFalse(word, word in csv)
        for (file in dataFiles) assertFalse(file.name, FAKE_TOKEN in file.readText(Charsets.ISO_8859_1))
        for (file in app.cacheDir.walkTopDown().filter { it.isFile }) {
            assertFalse(file.name, FAKE_TOKEN in file.readText(Charsets.ISO_8859_1))
        }
        for (name in listOf("proto-accounts", "proto-settings", "credentials", "graph-state", "outlook-bell")) {
            assertFalse(name, FAKE_TOKEN in app.getSharedPreferences(name, Context.MODE_PRIVATE).all.toString())
        }
        assertFalse(FAKE_TOKEN in sync.currentState().toString())
        assertFalse(FAKE_TOKEN in app.imap.configs.toString())
    }

    @Test
    fun nothingThatNamesAnAccountOrItsPasswordLeaksIntoFiles() {
        addAccount("a", IMAP)
        app.pop3.answer = { throw Pop3UnavailableException("x") }
        addAccount("p", POP3)
        val csv = runBlocking { sync.exportLog() }.readText()

        assertEquals(3, csv.trim().lines().size)
        for (word in listOf(IMAP.host, IMAP.user, POP3.host, POP3.user, PASSWORD)) {
            assertFalse(word, word in csv)
        }
        assertTrue(dataFiles.isNotEmpty())
        for (file in dataFiles) assertFalse(file.name, PASSWORD in file.readText(Charsets.ISO_8859_1))
        for (name in listOf("proto-accounts", "proto-settings", "credentials")) {
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            assertFalse(name, PASSWORD in prefs.all.toString())
        }
    }

    @Test
    fun progressSeesLink() {
        addAccount("a")
        val dao = sync.mail.db.folderDao()
        val folder = runBlocking { dao.folders("a").single() }
        runBlocking { dao.updateCursors(folder.id, null, null, null, null, null, null, null) }
        val fake = FakeSyncer()
        // Three runs that only move the link, then one that finishes.
        fake.onSync = {
            val n = fake.synced.size
            if (n < 3) dao.updateLinkCursors(folder.id, "link-$n", null, null) else dao.updateLinkCursors(folder.id, "link-$n", 1, 0)
            SyncResult.Ok(0)
        }
        val linked = AppSync(
            app, app.imap, app.pop3, { app.now }, Executor { it.run() }.asCoroutineDispatcher(),
            database = sync.mail.db, syncers = { fake },
        )
        linked.returnedToApp()

        linked.fetch("a")

        assertEquals("the first fetch went on while only the link changed", 4, fake.synced.size)
    }

    private class Crash : Error()

    /** Stops the work in the process after [step], as a killed process would. */
    private fun crashAfter(step: String, work: suspend () -> Unit) {
        sync.logins.stepDone = { if (it == step) throw Crash() }
        try {
            runBlocking { work() }
        } catch (_: Crash) {
            // The process is gone.
        } finally {
            sync.logins.stepDone = {}
        }
    }

    private fun restart(): AppSync = app.createSync().also { runBlocking { it.finishLeftovers() } }

    private fun pop3Dir(id: String) = File(app.filesDir, "pop3/$id")

    private fun rows(id: String) = runBlocking {
        val db = sync.mail.db
        Triple(
            db.accountDao().accounts().count { it.id == id },
            db.pop3MailDao().forAccount(id).size,
            db.folderDao().folders(id).size,
        )
    }

    private fun pop3Row(id: String) = Pop3MailEntity(
        accountId = id, uidl = "u", mailId = null, messageId = null, date = null, source = null, sha256 = null,
        state = Pop3State.OPEN, quiet = false, matched = false, fetchedAt = null,
    )

    @Test
    fun crashWhileAdding() {
        for (step in listOf("marked", "password", "written")) {
            val id = "n-$step"
            crashAfter(step) { sync.logins.add(MailAccount(id, IMAP, "anna@example.test"), PASSWORD) }

            val next = restart()

            val known = next.currentState().accounts.any { it.account.id == id }
            if (known) assertEquals(step, PASSWORD, CredentialStore(app).load(id)) else assertNull(step, secret(id))
            assertEquals(step, step == "written", known)
            assertTrue(step, MailAccountStore(app).unfinished.isEmpty())
        }
    }

    @Test
    fun crashWhileDeleting() {
        for (step in listOf("removed", "password", "state", "files", "rows")) {
            val id = "d-$step"
            app.pop3.answer = { Pop3Listing.Uidls(emptyList(), null) }
            addAccount(id, POP3)
            pop3Dir(id).apply { mkdirs() }.resolve("mail.eml").writeText("x")
            runBlocking { sync.mail.db.pop3MailDao().insert(pop3Row(id)) }

            crashAfter(step) { sync.deleteNow(id) }
            val next = restart()

            assertNull(step, next.currentState().accounts.find { it.account.id == id })
            assertNull(step, secret(id))
            assertEquals(step, Triple(0, 0, 0), rows(id))
            assertFalse(step, pop3Dir(id).exists())
            assertTrue(step, MailAccountStore(app).unfinished.isEmpty())
        }
    }

    @Test
    fun damagedList() {
        addAccount("a")
        pop3Dir("a").apply { mkdirs() }.resolve("mail.eml").writeText("x")
        val before = rows("a")
        app.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE).edit().putString("accounts", "{kaputt").commit()

        restart()

        assertEquals(before, rows("a"))
        assertTrue(pop3Dir("a").resolve("mail.eml").exists())
        assertTrue(secret("a") != null)
    }

    @Test
    fun resetClearsPop3Rows() {
        runBlocking {
            val db = sync.mail.db
            for ((i, id) in listOf("a", "b").withIndex()) {
                db.accountDao().insertAccount(AccountEntity(id, AccountKind.POP3, id, 0, i))
                db.pop3MailDao().insert(pop3Row(id))
            }

            MailStore(db).resetAccount("a")

            assertEquals(0, db.pop3MailDao().forAccount("a").size)
            assertEquals(1, db.pop3MailDao().forAccount("b").size)
        }
    }
    // --- deleting an account with mails in the outbox and drafts ---

    private val MAIL = IMAP.copy(user = "anna@example.test")

    private fun newDraft(accountId: String, withFile: Boolean = false, empty: Boolean = false): Long = runBlocking {
        val id = sync.drafts.create(
            com.prudii.mail.data.db.DraftEntity(
                accountId = accountId, kind = com.prudii.mail.data.db.DraftKind.NEW, originalId = null, inReplyTo = null,
                references = emptyList(),
                to = if (empty) emptyList() else listOf(com.prudii.mail.rules.Recipient("to@example.test")),
                cc = emptyList(), bcc = emptyList(), subject = if (empty) "" else "Betreff", text = if (empty) "" else "Hallo",
                quoteText = null, quoteHtml = null, createdAt = 0, updatedAt = 0,
            ),
        )
        if (withFile) sync.drafts.addFile(id, "a.txt", "text/plain") { it.write("inhalt".toByteArray()) }
        id
    }

    private fun queued(accountId: String): Long =
        (runBlocking { sync.outbox.queue(newDraft(accountId)) } as com.prudii.mail.data.QueueMail.Queued).id

    private val outboxDir get() = File(app.filesDir, "outbox")
    private fun draftDir(id: Long) = File(app.filesDir, "drafts/$id")
    private fun outboxRows() = runBlocking { sync.mail.db.outboxDao().all() }

    @Test
    fun deleteAccount() {
        addAccount("a", MAIL)
        addAccount("b", MAIL.copy(user = "bert@example.test"))
        queued("a")
        queued("a")
        val draft = newDraft("a", withFile = true)
        newDraft("a", empty = true)
        queued("b")
        val other = newDraft("b", withFile = true)
        val filesBefore = outboxDir.listFiles().orEmpty().map { it.name }.toSet()
        val rowsOfA = outboxRows().filter { it.accountId == "a" }
        val draftsOfA = runBlocking { sync.mail.db.draftDao().ofAccount("a") }.map { it.id }
        assertEquals(3, filesBefore.size)
        assertTrue(draftDir(draft).listFiles().orEmpty().isNotEmpty())

        // Two mails and one draft; the empty draft does not count.
        assertEquals(3, runBlocking { sync.unsentMails("a") })
        assertEquals(0, runBlocking { sync.unsentMails("zz") })

        runBlocking { sync.deleteNow("a") }

        assertTrue(outboxRows().none { it.accountId == "a" })
        assertEquals(1, outboxRows().size)
        assertTrue(rowsOfA.none { File(outboxDir, it.source).exists() })
        assertEquals(1, outboxDir.listFiles().orEmpty().size)
        assertTrue(draftsOfA.none { draftDir(it).exists() })
        assertTrue(runBlocking { sync.mail.db.draftDao().ofAccount("a") }.isEmpty())
        // The second account keeps its row, its mail file, its draft and the draft's file.
        assertEquals("b", outboxRows().single().accountId)
        assertTrue(File(outboxDir, outboxRows().single().source).exists())
        assertTrue(draftDir(other).listFiles().orEmpty().isNotEmpty())
        assertEquals(2, runBlocking { sync.mail.db.draftDao().ofAccount("b") }.size)
    }

    @Test
    fun deleteWhileSending() {
        app.sendWaitMillis = 300
        addAccount("a", MAIL)
        queued("a")
        app.now += com.prudii.mail.sync.UNDO_MILLIS + 1_000
        val uploading = CompletableDeferred<Unit>()
        app.server.uploading = { uploading.complete(Unit); awaitCancellation() }
        val next = java.util.concurrent.atomic.AtomicReference<Long?>(-1L)
        val runner = Thread { runBlocking { next.set(sync.outboxRunner.run()) } }.also { it.start() }
        runBlocking { kotlinx.coroutines.withTimeout(10_000) { uploading.await() } }
        val workBefore = outboxWork()

        // Nobody finishes the upload: after the wait the send is cancelled and the account goes.
        runBlocking { sync.deleteNow("a") }
        runner.join(10_000)

        assertFalse(runner.isAlive)
        // The run asks for no next run: its mail goes with the account, so the worker has nothing to come back for.
        assertEquals(null, next.get())
        assertTrue(outboxRows().isEmpty())
        assertTrue(outboxDir.listFiles().orEmpty().isEmpty())
        assertTrue(app.server.delivered.isEmpty())
        // Nothing was queued again: no new work, and a run finds nothing to send.
        assertEquals(workBefore, outboxWork())
        app.server.uploading = {}
        app.now += 2 * MIN
        runBlocking { sync.outboxRunner.run() }
        assertTrue(app.server.delivered.isEmpty())
    }

    @Test
    fun deleteThatFailsKeepsSending() {
        addAccount("a", MAIL)
        queued("a")
        app.now += com.prudii.mail.sync.UNDO_MILLIS + 1_000
        // The account cannot be removed: it stays, and so does its mail, which is sent after all.
        try {
            runBlocking { sync.deleteNow("a") { throw java.io.IOException("disk") } }
            org.junit.Assert.fail("the failure must come out")
        } catch (_: java.io.IOException) {
        }
        assertEquals(1, outboxRows().size)
        // The outbox is woken at once, not only at the next fetch.
        assertTrue(outboxWork().isNotEmpty())
        runBlocking { sync.outboxRunner.run() }
        assertEquals(1, app.server.delivered.size)
    }

    @Test
    fun deleteCancelledWhileWaitingSendsAgain() {
        app.sendWaitMillis = 60_000
        addAccount("a", MAIL)
        queued("a")
        app.now += com.prudii.mail.sync.UNDO_MILLIS + 1_000
        val uploading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        app.server.uploading = { uploading.complete(Unit); release.await() }
        val runner = Thread { runBlocking { sync.outboxRunner.run() } }.also { it.start() }
        runBlocking { kotlinx.coroutines.withTimeout(10_000) { uploading.await() } }

        runBlocking {
            val delete = launch(Dispatchers.Default) { sync.deleteNow("a") }
            kotlinx.coroutines.delay(300)
            delete.cancelAndJoin()
        }
        release.complete(Unit)
        runner.join(10_000)
        assertEquals(1, app.server.delivered.size)

        // The cancel did not leave the account stopped: a new mail is sent.
        app.server.uploading = {}
        queued("a")
        app.now += com.prudii.mail.sync.UNDO_MILLIS + 1_000
        runBlocking { sync.outboxRunner.run() }
        assertEquals(2, app.server.delivered.size)
    }

    @Test
    fun deleteWaitsForASendThatEnds() {
        app.sendWaitMillis = 10_000
        addAccount("a", MAIL)
        queued("a")
        app.now += com.prudii.mail.sync.UNDO_MILLIS + 1_000
        val uploading = CompletableDeferred<Unit>()
        app.server.uploading = { uploading.complete(Unit); kotlinx.coroutines.delay(300) }
        val runner = Thread { runBlocking { sync.outboxRunner.run() } }.also { it.start() }
        runBlocking { kotlinx.coroutines.withTimeout(10_000) { uploading.await() } }

        runBlocking { sync.deleteNow("a") }
        runner.join(10_000)

        // The send was not cancelled: the server has the mail. Row and file are gone all the same.
        assertEquals(1, app.server.delivered.size)
        assertTrue(outboxRows().isEmpty())
        assertTrue(outboxDir.listFiles().orEmpty().isEmpty())
    }

    private fun outboxWork() =
        androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork(com.prudii.mail.sync.OUTBOX_NOW).get().map { it.id }.toSet()

    @Test
    fun accountsFlowFollowsTheNewOrder() {
        addAccount("a")
        addAccount("b")
        addAccount("c")
        fun mirrored() = runBlocking { sync.mail.db.accountDao().accountsFlow().first().map { it.id } }
        assertEquals(listOf("a", "b", "c"), mirrored())
        sync.reorderAccounts(listOf("c", "a", "b"))
        assertEquals(listOf("c", "a", "b"), sync.currentState().accounts.map { it.account.id })
        assertEquals(listOf("c", "a", "b"), mirrored())
        sync.resetAccountOrder()
        assertEquals(listOf("a", "b", "c"), mirrored())
    }
}
