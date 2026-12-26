package com.prudii.mail.account

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.AccountState
import com.prudii.mail.AppState
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FolderStep
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.inbox.CurrentFolder
import com.prudii.mail.inbox.FetchPhase
import com.prudii.mail.inbox.FirstFetch
import com.prudii.mail.proto.IMAP
import com.prudii.mail.proto.POP3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class)
class FirstFetchTrackerTest {
    private lateinit var db: AppDatabase
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var tracker: FirstFetchTracker
    private val kinds = mutableMapOf<String, AccountKind>()
    private val app = MutableStateFlow(AppState(emptyList(), false, true, false, false, null))

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("tracker.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "tracker.db").allowMainThreadQueries().build()
        prefs = context.getSharedPreferences("tracker-first-fetch", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        tracker = FirstFetchTracker(db, prefs) { kinds[it] }
    }

    @After fun tearDown() { db.close() }

    private fun account(id: String, kind: AccountKind = AccountKind.IMAP) = runBlocking {
        kinds[id] = kind
        db.accountDao().insertAccount(AccountEntity(id, kind, id, 0, 0))
    }

    private fun folder(id: String, path: String, done: Boolean, role: FolderRole = FolderRole.CUSTOM, synced: Boolean = true) = runBlocking {
        db.accountDao().insertFolder(
            FolderEntity(
                accountId = id, path = path, name = path, role = role, selectable = true, uidValidity = 1,
                syncedUpTo = if (done || synced) 10 else null, backfillTo = if (done) 0 else null, serverUidNext = null,
                serverMessages = null, flagsCheckedAt = null, syncedAt = if (synced) 1 else null,
            ),
        )
    }

    private fun mail(id: String, folderId: Long, remote: String) = runBlocking {
        db.accountDao().insertMail(
            MailEntity(
                accountId = id, folderId = folderId, remoteId = remote, messageId = null, gmailId = null, subject = "s", fromName = "f",
                fromAddress = "f@example.test", recipients = "", receivedAt = 1, preview = "", read = false, starred = false,
                attachments = emptyList(),
            ),
        )
    }

    private fun show(
        id: String, kind: AccountKind = AccountKind.IMAP, active: Boolean = false, fetching: Boolean = false,
        needsLogin: Boolean = false, outcome: FetchOutcome? = null,
    ) = AccountState(
        MailAccount(id, if (kind == AccountKind.POP3) POP3 else IMAP, "$id@example.test"), null, needsLogin, null, outcome, fetching,
        active = active,
    )

    private fun accounts(vararg shown: AccountState) { app.value = app.value.copy(accounts = shown.toList()) }

    private fun states(check: (List<FirstFetch>) -> Boolean = { true }): List<FirstFetch> = runBlocking {
        withTimeout(10_000) { tracker.states(app).first(check) }
    }

    @Test fun twoFoldersDoneOneOpen() = runBlocking {
        account("a")
        folder("a", "INBOX", true, FolderRole.INBOX)
        folder("a", "One", true)
        val open = folder("a", "Two", false)
        accounts(show("a", active = true))
        tracker.consider("a")
        tracker.step(FolderStep("a", open, 10, 20))
        val card = states { it.isNotEmpty() && it[0].folder != null }.single()
        assertEquals(FetchPhase.RUNNING, card.phase)
        assertEquals(2, card.foldersDone)
        assertEquals(3, card.folders)
        assertEquals(CurrentFolder("Two", FolderRole.CUSTOM, 10, 20), card.folder)
    }

    @Test fun aNewFolderAfterTheFirstFetchShowsNoCard() = runBlocking {
        account("a")
        folder("a", "INBOX", true, FolderRole.INBOX)
        accounts(show("a"))
        tracker.consider("a")
        folder("a", "New", false)
        tracker.consider("a")
        assertEquals(emptyList<FirstFetch>(), states())
    }

    @Test fun aNewUidValidityShowsNoCard() = runBlocking {
        account("a")
        val inbox = folder("a", "INBOX", true, FolderRole.INBOX)
        accounts(show("a"))
        tracker.consider("a")
        MailStore(db).startReload(inbox, 2)
        tracker.consider("a")
        assertEquals(emptyList<FirstFetch>(), states())
    }

    @Test fun anExistingAccountGetsTheMarkQuietly() = runBlocking {
        account("a")
        folder("a", "INBOX", true, FolderRole.INBOX)
        accounts(show("a"))
        tracker.consider("a")
        assertEquals(emptyList<FirstFetch>(), states())
        assertTrue("a" in prefs.getStringSet("done", emptySet()).orEmpty())
    }

    @Test fun anAccountThatIsResetIsInItsFirstFetchAgain() = runBlocking {
        account("a")
        val inbox = folder("a", "INBOX", false, FolderRole.INBOX, synced = false)
        accounts(show("a", active = true))
        tracker.consider("a")
        db.folderDao().updateCursors(inbox, 1, 10, 0, null, null, null, 5)
        assertEquals(FetchPhase.DONE, states { it.isNotEmpty() && it[0].phase == FetchPhase.DONE }.single().phase)
        MailStore(db).resetAccount("a")
        folder("a", "INBOX", false, FolderRole.INBOX, synced = false)
        tracker.consider("a")
        assertEquals(FetchPhase.RUNNING, states { it.isNotEmpty() && it[0].phase != FetchPhase.DONE }.single().phase)
    }

    @Test fun stuckEndsTheFirstFetch() = runBlocking {
        account("a")
        folder("a", "INBOX", true, FolderRole.INBOX)
        folder("a", "Broken", false)
        accounts(show("a"))
        tracker.consider("a")
        assertEquals(FetchPhase.WAITING, states { it.isNotEmpty() }.single().phase)
        tracker.ended("a", stuck = true)
        assertEquals(FetchPhase.DONE, states { it.firstOrNull()?.phase == FetchPhase.DONE }.single().phase)
    }

    @Test fun betweenTwoPartsTheAccountStaysRunning() = runBlocking {
        account("a")
        folder("a", "INBOX", true, FolderRole.INBOX)
        folder("a", "Two", false)
        accounts(show("a", active = true, fetching = true))
        tracker.consider("a")
        assertEquals(FetchPhase.RUNNING, states { it.isNotEmpty() }.single().phase)
        accounts(show("a", active = false, fetching = true))
        assertEquals(FetchPhase.RUNNING, states { it.isNotEmpty() }.single().phase)
        accounts(show("a", active = false, fetching = false, outcome = FetchOutcome.Failed(com.prudii.mail.mail.net.ConnectionTrouble.SERVER)))
        assertEquals(FetchPhase.FAILED, states { it.firstOrNull()?.phase == FetchPhase.FAILED }.single().phase)
    }

    @Test fun onlyOneAccountRunsAtATime() = runBlocking {
        account("a")
        account("b")
        for (id in listOf("a", "b")) {
            folder(id, "INBOX", true, FolderRole.INBOX)
            folder(id, "Two", false)
            tracker.consider(id)
        }
        accounts(show("a", active = false, fetching = true), show("b", active = true, fetching = true))
        val cards = states { it.size == 2 }
        assertEquals(listOf(FetchPhase.WAITING, FetchPhase.RUNNING), cards.map { it.phase })
    }

    @Test fun aRefusedLoginIsNotInTheCard() = runBlocking {
        account("a")
        folder("a", "INBOX", false, FolderRole.INBOX, synced = false)
        accounts(show("a", needsLogin = true))
        tracker.consider("a")
        assertEquals(emptyList<FirstFetch>(), states())
    }

    @Test fun pop3CountsOnlyMails() = runBlocking {
        account("p", AccountKind.POP3)
        val inbox = folder("p", "INBOX", false, FolderRole.INBOX, synced = false)
        accounts(show("p", AccountKind.POP3, active = true))
        tracker.consider("p")
        assertEquals(0, states { it.isNotEmpty() }.single().mails)
        mail("p", inbox, "1")
        mail("p", inbox, "2")
        val card = states { it.firstOrNull()?.mails == 2 }.single()
        assertEquals(0, card.folders)
        assertEquals(0, card.foldersDone)
        assertNull(card.folder)
        assertTrue(card.pop3)
    }
}
