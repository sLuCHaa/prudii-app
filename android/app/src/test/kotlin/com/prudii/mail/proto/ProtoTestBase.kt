package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.prudii.mail.PrudiiApp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.auth.GoogleAuthApi
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftAuthApi
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.graph.FakeGraphMailbox
import com.prudii.mail.mail.pop3.Pop3Item
import java.io.OutputStream
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapMailbox
import com.prudii.mail.mail.imap.MailFlag
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Outcome
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.pop3.Pop3Session
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

internal const val START = 1_800_000_000_000L
internal const val MIN = 60_000L
internal const val PASSWORD = "geheim-Wort-4711"

/** What the fake sign-ins hand out. It must never be found in a file, the log or an export. */
internal const val FAKE_TOKEN = "tok-geheim-9f3a-4711"
internal const val GMAIL_USER = "gerda@gmail.test"
internal const val OUTLOOK_USER = "olaf@outlook.test"

internal val GMAIL = ServerSettings(AccountKind.GMAIL, "imap.gmail.com", 993, MailSecurity.TLS, GMAIL_USER)
internal val OUTLOOK = ServerSettings(
    AccountKind.OUTLOOK, "outlook.office365.com", 993, MailSecurity.TLS, OUTLOOK_USER, "login-1",
)

internal val IMAP = ServerSettings(AccountKind.IMAP, "imap.test", 993, MailSecurity.TLS, "anna")
internal val POP3 = ServerSettings(AccountKind.POP3, "pop.test", 995, MailSecurity.TLS, "bert")

class FakeImap : ImapClient {
    val configs = mutableListOf<ImapConfig>()
    var answer: suspend () -> FolderState = { FolderState(uidValidity = 1, uidNext = 5, messages = 4) }
    var idleScript: (ImapConfig) -> Flow<IdleEvent> = { flow { awaitCancellation() } }

    /** Runs when a connection has been opened, before the work starts. */
    var onConnect: suspend (ImapConfig) -> Unit = {}
    var open = 0

    /** UIDs of the 90 day window of the inbox. */
    var since: List<Long> = emptyList()

    /** UIDs of the inbox that are older than the window. */
    var older: List<Long> = emptyList()

    /** UIDs that the server holds as read: set by [ImapMailbox.setFlag] or by a test. */
    val readUids = mutableSetOf<Long>()

    /** Runs before the mails of these UIDs are read. */
    var onMails: suspend (List<Long>) -> Unit = {}

    /** What the work did on the server: "ro" and "rw" for each folder it opened. */
    val calls = mutableListOf<String>()
    var mostOpenAtOnce = 0

    /** The host of every connection that opened a folder for writing. */
    val writesTo = mutableListOf<String>()
    private var host = ""

    /** What the mailbox of the work says about each mail it is asked for (UIDs from the answer of [answer]). */
    var mailFor: (Long) -> NewMail = { uid ->
        NewMail(
            uid.toString(), "<m$uid@test>", null, "subject $uid", "from", "from@example.test", "to@example.test", START,
            MailFlags(read = false, starred = false), emptyList(), "text $uid", null,
        )
    }

    override suspend fun inboxState(config: ImapConfig): FolderState {
        configs += config
        // As the real client does: the token is asked for when the login happens.
        (config.auth as? ImapAuth.OAuth)?.let { check(it.token().isNotEmpty()) }
        return answer()
    }

    override suspend fun <T> mailbox(config: ImapConfig, work: suspend ImapMailbox.() -> T): T {
        configs += config
        (config.auth as? ImapAuth.OAuth)?.let { check(it.token().isNotEmpty()) }
        open++
        host = config.host
        mostOpenAtOnce = maxOf(mostOpenAtOnce, open)
        try {
            onConnect(config)
            return FakeMailbox().work()
        } finally {
            open--
        }
    }

    /** Folders besides the inbox, by role. */
    var extraFolders: List<FolderRole> = emptyList()

    /** One inbox; every UID below the UID next of [answer] is a mail. */
    private inner class FakeMailbox : ImapMailbox {
        private var next = 1L
        override val isGmail = false
        override suspend fun folders() = listOf(RemoteFolder("INBOX", "INBOX", FolderRole.INBOX, true)) +
            extraFolders.map { RemoteFolder(it.name, it.name, it, true) }
        override suspend fun status(path: String) = answer()
        override suspend fun open(path: String, writable: Boolean) = answer().also {
            next = it.uidNext
            calls += if (writable) "rw" else "ro"
            if (writable) writesTo += host
        }
        override suspend fun uidsSince(day: LocalDate) = since
        override suspend fun uidsAbove(uid: Long) = ((uid + 1) until next).toList()
        override suspend fun uidsBelow(uid: Long) = older.filter { it < uid }
        override suspend fun uidsByMessageId(messageId: String) = emptyList<Long>()
        override suspend fun flags(fromUid: Long, toUid: Long) =
            (fromUid..minOf(toUid, next - 1)).associateWith { MailFlags(read = it in readUids, starred = false) }
        override suspend fun mails(uids: List<Long>): List<NewMail> {
            onMails(uids)
            return uids.map(mailFor)
        }
        override suspend fun setFlag(uid: Long, flag: MailFlag, on: Boolean) {
            if (flag == MailFlag.SEEN) if (on) readUids += uid else readUids -= uid
        }
        override suspend fun move(uid: Long, targetPath: String) = Unit
        override suspend fun expunge(uid: Long) = Unit
    }

    override fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit>,
    ): Flow<IdleEvent> = idleScript(config)
}

class FakePop3 : Pop3Client {
    val configs = mutableListOf<Pop3Config>()
    var answer: suspend () -> Pop3Listing = { Pop3Listing.Uidls(listOf("a"), null) }

    override suspend fun list(config: Pop3Config): Pop3Listing {
        configs += config
        return answer()
    }

    /** The UIDLs the sessions deleted. */
    val deleted = mutableListOf<String>()

    /** Runs before a mail of this UIDL is read. */
    var onRetrieve: suspend (String) -> Unit = {}

    /** [answer] drives it: a list of UIDLs is a mailbox with these mails, any other answer stops the session. */
    override suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T> {
        configs += config
        val listing = answer()
        if (listing !is Pop3Listing.Uidls) return Pop3Outcome.Stopped(listing)
        val uidls = listing.values
        val session = object : Pop3Session {
            override val items = uidls.mapIndexed { i, uidl -> Pop3Item(i + 1, uidl) }
            override val loginDelaySeconds = listing.loginDelaySeconds
            override suspend fun sizes() = items.associate { it.number to 100L }
            override suspend fun headers(number: Int): ByteArray? = null
            override suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean {
                val uidl = items.first { it.number == number }.uidl
                onRetrieve(uidl)
                into.write(
                    ("From: a@example.test\r\nTo: b@example.test\r\nSubject: s $uidl\r\n" +
                        "Message-ID: <$uidl@example.test>\r\nDate: Tue, 15 Jan 2027 10:00:00 +0000\r\n\r\ntext\r\n")
                        .toByteArray(),
                )
                return true
            }
            override suspend fun delete(number: Int) {
                deleted += items.first { it.number == number }.uidl
            }
        }
        return Pop3Outcome.Done(work(session))
    }
}

class FakeGoogle : GoogleAuthApi {
    var available = true
    var authorize: () -> GoogleGrant = { GoogleGrant.Token(FAKE_TOKEN) }
    val authorized = mutableListOf<String>()

    override fun isAvailable() = available

    override fun chooseAccountIntent() = Intent()

    override suspend fun authorize(email: String): GoogleGrant {
        authorized += email
        return authorize()
    }

    var grant: (Intent?) -> GoogleGrant = { GoogleGrant.Token(FAKE_TOKEN) }

    override fun grantFrom(data: Intent?): GoogleGrant = grant(data)

    override suspend fun clear(token: String) = Unit
}

class FakeMicrosoft : MicrosoftAuthApi {
    var graph: () -> String = { FAKE_TOKEN }
    var imap: () -> String = { FAKE_TOKEN }
    var signIn: () -> MicrosoftLogin = { MicrosoftLogin("login-1", OUTLOOK_USER) }
    val removed = mutableListOf<String>()
    var signIns = 0
    var imapAsks = 0

    override suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean) =
        if (scopes.any { "IMAP" in it }) imap() else graph()

    override suspend fun signIn(
        activity: Activity,
        scopes: List<String>,
        alsoAuthorize: List<String>,
        loginHint: String?,
    ): MicrosoftLogin {
        if (alsoAuthorize.isEmpty() && scopes.any { "IMAP" in it }) imapAsks++ else signIns++
        return signIn()
    }

    override suspend fun remove(loginId: String) {
        removed += loginId
    }
}

fun microsoftTrouble(trouble: MicrosoftTrouble): () -> Nothing = { throw MicrosoftAuthException(trouble, "7") }


/** The real app without a network. Everything runs at once, on the calling thread. */
class TestPrudiiApp : PrudiiApp() {
    val imap = FakeImap()
    val pop3 = FakePop3()
    val google = FakeGoogle()
    val microsoft = FakeMicrosoft()
    val graph = FakeGraphMailbox().also {
        it.folder("inbox", "Inbox", wellKnown = "inbox")
    }
    var now = START

    /** The threads that asked the clock of [AppSync]: [AppSync.core] asks it for every state of the device. */
    val clockThreads: java.util.Queue<Thread> = java.util.concurrent.ConcurrentLinkedQueue()
    val server = FakeMailServer()

    /** Set before the first use of [sync]: how long deleting an account waits for a running send. */
    var sendWaitMillis = 30_000L

    override fun onCreate() {
        FakeAndroidKeyStore.install()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            this,
            Configuration.Builder()
                .setExecutor { it.run() }
                .setTaskExecutor { it.run() }
                .setWorkerFactory(IdleWorkerFactory())
                .build(),
        )
        super.onCreate()
    }

    public override fun createSync() =
        AppSync(
            this, imap, pop3, { clockThreads.add(Thread.currentThread()); now }, Executor { it.run() }.asCoroutineDispatcher(),
            google, microsoft, graph, testDatabase(this),
            senders = { server.sender(it) }, sentBoxes = { server.box(it) }, sendWaitMillis = sendWaitMillis,
        )
}

/** Queries run on the calling thread, so that a test sees the result of a call when it returns. */
fun testDatabase(context: Context): AppDatabase =
    Room.databaseBuilder(context, AppDatabase::class.java, "prudii.db")
        .allowMainThreadQueries()
        .setQueryCoroutineContext(Executor { it.run() }.asCoroutineDispatcher())
        .build()

private class IdleWorkerFactory : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker = object : Worker(appContext, workerParameters) {
        override fun doWork() = Result.success()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = TestPrudiiApp::class)
abstract class ProtoTestBase {
    protected val app: TestPrudiiApp get() = ApplicationProvider.getApplicationContext()
    protected val sync: AppSync get() = app.sync

    @After
    fun closeWorkDatabase() = WorkManagerTestInitHelper.closeWorkDatabase()

    protected fun save(
        id: String,
        server: ServerSettings = IMAP,
        password: String = PASSWORD,
    ): SaveResult = runBlocking { sync.save(id, server, password) }

    protected fun addAccount(id: String, server: ServerSettings = IMAP) =
        assertEquals(SaveResult.SAVED, save(id, server))

    protected fun account(id: String, of: AppSync = sync): AccountState =
        of.currentState().accounts.single { it.account.id == id }

    /** Lets time pass, by default with the device switched on. */
    protected fun pass(minutes: Long, deviceOn: Boolean = true) {
        app.now += minutes * MIN
        if (deviceOn) ShadowSystemClock.advanceBy(Duration.ofMinutes(minutes))
    }

    protected fun exempt(value: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(app.packageName, value)
    }

    protected val alarmTimes: List<Long>
        get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .map { it.triggerAtMs }
}
