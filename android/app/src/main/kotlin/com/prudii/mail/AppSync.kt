package com.prudii.mail

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.prudii.mail.AccountMirrorGate
import com.prudii.mail.MailCore
import com.prudii.mail.R
import com.prudii.mail.account.*
import com.prudii.mail.account.FetchCount
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.DraftStore
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.OutboxStore
import com.prudii.mail.data.ScamStore
import com.prudii.mail.data.SignatureStore
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountInfo
import com.prudii.mail.data.db.AccountMirror
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.data.db.openDatabase
import com.prudii.mail.inbox.FirstFetch
import com.prudii.mail.mail.DefaultMailContentLoader
import com.prudii.mail.mail.MailContentLoader
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.auth.AccountTokens
import com.prudii.mail.mail.auth.GoogleAuth
import com.prudii.mail.mail.auth.GoogleAuthApi
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftAuth
import com.prudii.mail.mail.auth.MicrosoftAuthApi
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MsalMicrosoftAuthApi
import com.prudii.mail.mail.auth.PlayGoogleAuthApi
import com.prudii.mail.mail.auth.TokenAccount
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.check.AccountCheck
import com.prudii.mail.mail.check.MailboxCheck
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.GraphActions
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphGoneException
import com.prudii.mail.mail.graph.GraphMailClient
import com.prudii.mail.mail.graph.GraphSyncer
import com.prudii.mail.mail.graph.OkHttpGraphClient
import com.prudii.mail.mail.graph.OutlookBell
import com.prudii.mail.mail.graph.PrefsGraphStateStore
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapActions
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapConfigLookup
import com.prudii.mail.mail.imap.ImapSyncer
import com.prudii.mail.mail.pop3.Pop3Actions
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Files
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3Store
import com.prudii.mail.mail.pop3.Pop3Syncer
import com.prudii.mail.mail.pop3.PrefsPop3StateStore
import com.prudii.mail.mail.pop3.SocketPop3Client
import com.prudii.mail.mail.send.Filed
import com.prudii.mail.mail.send.GraphSender
import com.prudii.mail.mail.send.GraphSentBox
import com.prudii.mail.mail.send.ImapSentBox
import com.prudii.mail.mail.send.MailSender
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.Pop3SentBox
import com.prudii.mail.mail.send.SentBox
import com.prudii.mail.mail.send.SmtpSender
import com.prudii.mail.mail.smtp.SmtpClient
import com.prudii.mail.mail.smtp.SocketSmtpClient
import com.prudii.mail.sync.InstantSync
import com.prudii.mail.sync.LoggedSender
import com.prudii.mail.sync.LoginNotifier
import com.prudii.mail.sync.MailActions
import com.prudii.mail.sync.OutboxRunner
import com.prudii.mail.sync.OutboxScheduler
import com.prudii.mail.sync.SamsungBattery
import com.prudii.mail.settings.BatteryChoices
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.sync.SyncCore
import com.prudii.mail.sync.SyncLog
import com.prudii.mail.sync.SyncPauseStore
import com.prudii.mail.sync.SyncTrigger
import com.prudii.mail.sync.planSync
import com.prudii.mail.ui.SyncRun
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Includes waiting for a run in progress. */
private const val FETCH_LIMIT_MILLIS = 90_000L

/** One part of a long first fetch, from its turn on. */
private const val PART_LIMIT_MILLIS = 40_000L

data class AccountState(
    val account: MailAccount,
    /** Why the account runs slower than chosen; null if it does not. */
    val slower: SlowReason?,
    val needsLogin: Boolean,
    /** When the login was refused; null if that is not known. */
    val loginSince: Long?,
    val outcome: FetchOutcome?,
    val fetching: Boolean,
    /** What its fetches have told, also those nobody asked for. */
    val run: SyncRun = SyncRun(),
    /** A fetch of this account is on, not only asked for. */
    val active: Boolean = false,
)

internal fun syncRun(count: FetchCount?, asked: Boolean): SyncRun = (count ?: FetchCount()).let {
    SyncRun(asked || it.active > 0, asked, it.ended, it.arrived, it.last)
}

data class AppState(
    val accounts: List<AccountState>,
    val keepAlive: Boolean,
    val notificationsAllowed: Boolean,
    /** Ask for the list of apps that never sleep. */
    val samsungStep: Boolean,
    /** The device kept Prudii from fetching. */
    val paused: Boolean,
    /** From when to when there was no fetch; null if it is not [paused], or if the time is not known. */
    val pause: LongRange?,
)

/** Everything behind the test screen. Lives as long as the process, so its work does too. */
class AppSync(
    context: Context,
    imapClient: ImapClient = AngusImapClient(),
    pop3Client: Pop3Client = SocketPop3Client(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Must allow blocking calls. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val googleApi: GoogleAuthApi = PlayGoogleAuthApi(context),
    microsoftApi: MicrosoftAuthApi = MsalMicrosoftAuthApi(context, R.raw.msal_config),
    graph: GraphMailClient = OkHttpGraphClient(clock),
    private val database: AppDatabase = openDatabase(context),
    /** For tests: the syncers to use in place of the real ones. */
    syncers: ((AccountKind) -> MailboxSyncer?)? = null,
    /** For tests: the remote actions of an IMAP login in place of the real ones. */
    actions: ((ImapConfig) -> RemoteActions)? = null,
    smtpClient: SmtpClient = SocketSmtpClient(),
    /** For tests: the senders in place of SMTP and Graph. */
    senders: ((AccountKind) -> MailSender?)? = null,
    /** For tests: the Sent folders in place of the real ones. */
    sentBoxes: ((AccountKind) -> SentBox?)? = null,
    /** How long deleting an account waits for a running send before it cancels it. */
    private val sendWaitMillis: Long = com.prudii.mail.sync.SEND_WAIT_MILLIS,
) {
    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Keeps quick changes in the order of the taps. */
    private val inOrder = dispatcher.limitedParallelism(1)
    private val prefs = context.getSharedPreferences("proto-settings", Context.MODE_PRIVATE)

    private val accounts = MailAccountStore(context)
    private val log = SyncLog(context, clock)
    private val loginNotifier = LoginNotifier(
        context,
        title = { id -> accounts.find(id)?.title },
        open = { id -> openAccountIntent(appContext, id) },
    )

    /** One store for the whole process: AppSync and SyncCore must tell the same refusal only once. */
    private val pauses = SyncPauseStore(context, clock) { id, needed ->
        if (needed) loginNotifier.show(id) else loginNotifier.cancel(id)
    }
    private val pop3States = PrefsPop3StateStore(context)
    private val graphStates = PrefsGraphStateStore(context)
    private val bell = BellState(context)
    private val microsoft = MicrosoftAuth(microsoftApi)
    private val tokens = AccountTokens(
        find = { id -> accounts.find(id)?.server?.let { TokenAccount(it.kind, it.user, it.loginId) } },
        google = GoogleAuth(googleApi),
        microsoft = microsoft,
    )
    internal val logins = AccountLogins(
        accounts, CredentialStore(context), pauses, pop3States, graphStates, bell, tokens, microsoft,
    )
    private val locks = AccountLocks()
    private val store = MailStore(database)
    private val mirrorGate = AccountMirrorGate(AccountMirror(database)) {
        accounts.accounts.value.mapIndexed { index, it -> AccountInfo(it.id, it.server.kind, it.title, it.color, index) }
    }

    /** Set while the app is on the screen; then a first fetch that is not finished goes on at once. */
    @Volatile private var visible = false
    private val tracker = FirstFetchTracker(
        database, appContext.getSharedPreferences("first-fetch", Context.MODE_PRIVATE),
    ) { id -> accounts.find(id)?.server?.kind }
    private val imapSyncer = ImapSyncer(imapClient, { logins.imap(it) }, store, database, clock, onTrouble = {}, onStep = tracker::step)

    private val graphCalls = GraphCalls(tokens, graph)
    private val graphSyncer = GraphSyncer(graphCalls, store, database, clock, onTrouble = {}, onStep = tracker::step)
    private val pop3Files = Pop3Files(File(appContext.filesDir, "pop3"), dispatcher)
    private val pop3Store = Pop3Store(database, store, pop3Files, clock)

    /** Loads the parts of mails that the list did not bring; the reader and the attachment rows use [parts]. */
    val contentLoader: MailContentLoader = DefaultMailContentLoader(
        database, store, locks, imapClient, { logins.imap(it) }, graphCalls, pop3Files,
    )
    val parts = PartCache(File(appContext.cacheDir, "parts"), contentLoader)
    private val mailIdsOf: suspend (String) -> List<Long> = { database.mailDao().idsOfAccount(it) }
    private val pop3Syncer = Pop3Syncer(
        pop3Client, { logins.pop3(it) }, pop3States, pop3Store,
        { accounts.find(it)?.server?.pop3Rule ?: Pop3Rule() }, database, log, clock, {},
        { intervalMinutesOf(accounts.find(it)?.mode) },
    )

    private fun intervalMinutesOf(mode: SyncMode?): Int = when (mode) {
        SyncMode.EVERY_15 -> 15
        SyncMode.EVERY_30 -> 30
        SyncMode.EVERY_60, SyncMode.MANUAL -> 60
        else -> 5
    }

    private val syncersOf: (AccountKind) -> MailboxSyncer? = syncers ?: { kind ->
        when (kind) {
            AccountKind.IMAP, AccountKind.GMAIL -> imapSyncer
            AccountKind.OUTLOOK -> graphSyncer
            AccountKind.POP3 -> pop3Syncer
        }
    }
    /** The check for scams; the reader asks it to look again and to trust a sender. */
    val scamStore: ScamStore = ScamStore(database, context.getSharedPreferences("app-settings", Context.MODE_PRIVATE), clock)
        .also { store -> store.ownAddresses = { accounts.accounts.value.map { it.address } } }
    val settings = AppSettings(context)
    val notifier = MailNotifier(context, settings)
    private val syncer: AccountSyncer = AccountSyncer(
        accounts, logins, pauses, log, clock,
        bell, database, locks, mirrorGate, syncersOf,
        firstFetchOpen = ::goOn,
        remoteActions = actions ?: { config -> ImapActions(imapClient) { config } },
        graphActions = GraphActions(graphCalls, clock) {},
        pop3Actions = Pop3Actions(database, pop3Files),
        pop3Files = pop3Files,
        scam = scamStore,
        notifier = notifier,
        mayNotify = { id ->
            !visible && !settings.allNotificationsOff && settings.notify(id) &&
                appContext.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        },
        firstFetches = tracker,
    )

    /** What the screens read and do with mails. */
    val mail = MailCore(
        db = database,
        repository = MailRepository(database),
        actions = MailActions(database, clock) { id, delayMillis ->
            scope.launch {
                if (delayMillis > 0) delay(delayMillis)
                syncer.flush(id)
            }
        },
        syncers = syncersOf,
        locks = locks,
        clock = clock,
        onResult = { id, result, version ->
            if (result == SyncResult.NeedsLogin && pauses.loginRejected(id, version)) {
                syncer.report(id, FetchOutcome.LoginRejected)
            }
        },
        loginVersion = pauses::loginVersion,
        needsLogin = pauses::needsLogin,
        onHold = { pauses.isOnHold(it, clock()) },
        dispatcher = dispatcher,
    )

    /** The HTML signature of each account, one file each. */
    val signatures = SignatureStore(File(appContext.filesDir, "signatures"))
    private val draftsRoot = File(appContext.filesDir, "drafts")
    private val outboxRoot = File(appContext.filesDir, "outbox")
    internal val drafts = DraftStore(database, draftsRoot, clock)

    /** Makes the drafts of replies and forwards and loads the files of a forward. */
    internal val replies: ReplyFactory by lazy {
        ReplyFactory(
            appContext, database, drafts, parts, contentLoader,
            own = { accountId ->
                // The address of the mail's own account counts even while the account list is not loaded yet.
                val mine = accounts.find(accountId)?.let { listOf(it.address, it.server.user) }.orEmpty()
                (mine + states.first().accounts.flatMap { listOf(it.account.address, it.account.server.user) }).map { it.lowercase() }.toSet()
            },
            scope = scope,
        )
    }
    private val outboxStore = OutboxStore(database, outboxRoot, draftsRoot, clock, UUID.randomUUID().toString())
    private val outboxScheduler = OutboxScheduler(appContext)
    private val outboxMails = OutboxMails(database, { accounts.find(it) }, outboxRoot, draftsRoot, clock, { settings.sender(it).name }, { settings.composeFont to settings.composeSizePt })

    /** One sender per kind; its outcome goes to the log as one word. */
    private val senderOf: (AccountKind) -> MailSender? = { kind ->
        val real = senders?.invoke(kind) ?: when (kind) {
            AccountKind.OUTLOOK -> GraphSender(graphCalls, clock)
            else -> smtpSender
        }
        real?.let { LoggedSender(it, { id -> accounts.find(id)?.server?.kind }, log) }
    }
    private val smtpSender by lazy { SmtpSender(login = logins::smtp, refused = logins::smtpRefused) }

    private val sentBoxOf: (AccountKind) -> SentBox? = { kind ->
        sentBoxes?.invoke(kind) ?: when (kind) {
            AccountKind.IMAP, AccountKind.GMAIL -> ImapSentBox(imapClient, ImapConfigLookup { logins.imap(it) }, clock)
            AccountKind.OUTLOOK -> GraphSentBox(graphCalls)
            AccountKind.POP3 -> Pop3SentBox(pop3Store, locks, clock)
        }
    }

    /** After a filed copy the Sent folder is fetched, so that the mail shows there at once. POP3 keeps it on the device. */
    private inner class SyncingBox(private val inner: SentBox, private val kind: AccountKind) : SentBox by inner {
        override suspend fun file(mail: OutgoingMail): Filed = inner.file(mail).also { filed ->
            if (filed == Filed.DONE && kind != AccountKind.POP3) {
                val id = mail.accountId
                scope.launch { guarded("Sent folder") { syncSentFolder(id, kind) } }
            }
        }
    }

    private suspend fun syncSentFolder(id: String, kind: AccountKind) {
        val folder = mail.db.folderDao().folders(id).firstOrNull { it.role == FolderRole.SENT } ?: return
        val syncer = syncersOf(kind) as? MailboxSyncer ?: return
        locks.withAccount(id) { syncer.syncFolder(id, folder.id) }
    }

    /** Deletes the Outlook drafts of mails that were taken back. Only a draft is ever deleted; 404 counts as done. */
    private suspend fun cleanupDrafts() {
        for (entry in outboxStore.cleanups()) {
            val done = try {
                graphCalls.call(entry.accountId) { token ->
                    val state = draftState(token, entry.remoteId)
                    if (state != null && state.isDraft) delete(token, entry.remoteId)
                    true
                }
            } catch (e: GraphGoneException) {
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (done) outboxStore.cleanupDone(entry.accountId, entry.remoteId)
        }
    }

    internal val outboxRunner = OutboxRunner(
        store = outboxStore,
        sender = { id -> accounts.find(id)?.server?.kind?.let(senderOf) },
        sentBox = { id ->
            accounts.find(id)?.server?.kind?.let { kind -> sentBoxOf(kind)?.let { SyncingBox(it, kind) } }
        },
        mail = { row -> outboxMails.outgoing(row) },
        cleanup = ::cleanupDrafts,
        needsLogin = pauses::needsLogin,
        clock = clock,
    )

    /** Tells about mails that were not sent or are unclear, while the app is not open. */
    private val outboxNotifier = OutboxNotifier(appContext, settings) { accounts.find(it)?.displayName }

    /** One at a time, so that an old snapshot cannot post a note again after a newer one took it away. */
    private val noteLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun tellAboutOutbox(items: List<OutboxItem>) = noteLock.withLock {
        guarded("Outbox note") { outboxNotifier.update(items, clock(), appOpen = visible) }
    }

    /** The read happens under the lock too: a snapshot taken before waiting for it could be older than the one that went first. */
    private suspend fun tellAboutOutboxFresh() = noteLock.withLock {
        guarded("Outbox note") { outboxNotifier.update(outboxStore.all().first(), clock(), appOpen = visible) }
    }

    /** The outbox as it is now, once; a failing read is logged like any other trouble and tells nothing. */
    private suspend fun tellAboutOutboxNow() = tellAboutOutboxFresh()

    /** What the screens do with the outbox. */
    /** Whether a mail is being sent right now: an update waits for that. */
    suspend fun isSendingNow(): Boolean = outboxStore.isSending()

    val outbox = OutboxBridge(database, outboxStore, outboxMails, { accounts.find(it) }, dispatcher, undoMillis = { settings.undoSendSeconds * 1_000L }) { outboxScheduler.now(it) }

    /** The outbox page, the drafts page and their numbers. */
    internal val boxes: BoxScreens by lazy { BoxScreens(this, clock) }

    /** Wakes the sender if a mail is due or an Outlook draft is left to delete. Never throws. */
    private suspend fun wakeOutboxIfDue() = guarded("Outbox") {
        val next = outboxStore.nextWork()
        if ((next != null && next <= clock()) || outboxStore.cleanups().isNotEmpty()) outboxScheduler.now()
    }

    /** A new login: what waited for it goes back to the queue first, then the sender is woken. */
    private suspend fun signedInAgain(id: String) = guarded("Outbox login") {
        outboxStore.loginBack(id)
        outboxScheduler.now()
    }

    /** Every fetch ends with a look at the outbox. */
    private val fetchSyncer = object : MailSyncer {
        override suspend fun sync(accountId: String, scope: FetchScope): SyncResult = syncer.sync(accountId, scope).also {
            wakeOutboxIfDue()
            // Time passes without a change of rows: an unclear mail is asked about after 15 minutes.
            this@AppSync.scope.launch { tellAboutOutboxNow() }
        }
    }

    init {
        scope.launch {
            accounts.accounts.collect { guarded("Mirror") { mirrorGate.syncAll() } }
        }
        scope.launch { guarded("Outbox note") { outboxStore.all().collect { tellAboutOutbox(it) } } }
        // App start: shared files that were still loading when the last process ended will not be loaded any more.
        scope.launch { guarded("Draft files") { drafts.failOrphans() } }
        // App start: whatever waits is sent; strays of an interrupted queueing are swept.
        scope.launch {
            guarded("Outbox start") {
                outboxStore.sweep()
                // A mail left in SENDING by a dead process is only recovered by a run.
                outboxScheduler.now()
            }
        }
    }

    /** The IMAP client of the instant service: for Outlook the bell, which never pauses the account. */
    internal val instantClient = OutlookBell(imapClient, bell, clock)

    val core: SyncCore = SyncCore(
        context = context,
        accounts = accounts,
        syncer = fetchSyncer,
        instantService = InstantSync(context, instantClient, logins::imap),
        clock = clock,
        dispatcher = dispatcher,
        log = log,
        pauses = pauses,
    )

    init {
        // Wi-Fi is back: fetch once what was skipped on mobile data.
        runCatching {
            appContext.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    /** Network is back: what waits for it goes out. */
                    override fun onAvailable(network: android.net.Network) {
                        scope.launch { wakeOutboxIfDue() }
                    }

                    override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                        if (!capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                        ) {
                            val waiting = pauses.waitingForWifi()
                            if (waiting.isNotEmpty()) {
                                scope.launch { guarded("Wifi") { core.runner.runAccounts(waiting, SyncTrigger.SERVICE) } }
                            }
                        }
                    }
                },
            )
        }
    }

    init {
        // Power save mode comes and goes: plan again, so that push disconnects or comes back. Not possible in the manifest.
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) = reschedule()
                },
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    /** Adds accounts: checks first, saves only on success, then starts the first fetch. */
    internal val setup = run {
        val check = AccountCheck(imapClient, pop3Client, smtpClient)
        AccountSetup(
            online = { appContext.getSystemService(ConnectivityManager::class.java).activeNetwork != null },
            accounts = accounts, logins = logins, check = check, mailbox = MailboxCheck(graph, check),
            microsoft = microsoft, scope = scope,
            savePassword = ::saveAndReset, saveSignIn = ::saveSignInAndReset,
            signedIn = ::signedInAgain,
            saved = ::accountSaved,
        )
    }

    /** The account is saved: starts its first fetch. */
    private fun accountSaved(id: String) {
        scope.launch {
            guarded("Added") {
                syncer.report(id, null)
                applyChanges()
                startFetch(id, replace = true)
            }
        }
    }

    /** Takes accounts from a desktop backup; [openSignIn] shows the sign-in of an account that came without one. */
    internal fun importBridge(openSignIn: (String) -> Unit = {}, saved: (String) -> Unit = ::accountSaved) =
        ImportBridge(accounts, logins, settings, database, pop3Store, pauses, clock, saved, openSignIn, signatures)

    /** Writes the accounts of the phone into a backup the desktop app can read. */
    internal fun exportBridge() = ExportBridge(accounts, logins, settings, signatures)

    /** The running fetches by hand and first fetches; also guards [fetching], [rest] and [tried]. */
    private val fetches = HashMap<String, Job>()

    /** First fetches with more to load, and whether the last part got any further. */
    private val rest = HashMap<String, Boolean>()

    /** Accounts whose first fetch was started by opening the app. */
    private val tried = HashSet<String>()
    private val fetching = MutableStateFlow<Set<String>>(emptySet())

    /** Counts up when something without its own flow may have changed. */
    private val refreshes = MutableStateFlow(0)

    val states: Flow<AppState> =
        combine(accounts.accounts, syncer.outcomes, syncer.runs, fetching, refreshes) { _, _, _, _, _ -> currentState() }

    /** The accounts in their first fetch, at most twice a second. */
    val firstFetches: Flow<List<FirstFetch>> = tracker.states(states)

    fun currentState(): AppState {
        val accounts = accounts.accounts.value
        val device = core.deviceState()
        val slower = planSync(accounts.map { it.schedule() }, device).slower
        return AppState(
            accounts = accounts.map {
                AccountState(
                    account = it,
                    slower = slower[it.id],
                    needsLogin = pauses.needsLogin(it.id),
                    loginSince = pauses.loginSince(it.id),
                    outcome = syncer.outcomes.value[it.id],
                    fetching = it.id in fetching.value,
                    run = syncRun(syncer.runs.value[it.id], it.id in fetching.value),
                    active = (syncer.runs.value[it.id]?.active ?: 0) > 0,
                )
            },
            keepAlive = device.keepAlive,
            notificationsAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            samsungStep = SamsungBattery.isSamsung() && device.unrestricted &&
                !prefs.getBoolean("samsungDone", false),
            paused = prefs.getBoolean("paused", false),
            pause = pause(),
        )
    }

    private fun pause(): LongRange? {
        val from = prefs.getLong("pausedFrom", 0)
        return if (prefs.getBoolean("paused", false) && from > 0) from..prefs.getLong("noticedAt", 0) else null
    }

    fun refresh() = refreshes.update { it + 1 }

    /**
     * Remembers a gap until the user confirms it. Call this before [reschedule], because the
     * next run hides the gap. Time while the device was off does not count.
     */
    @SuppressLint("ApplySharedPref", "UseKtx")
    suspend fun noticePause() = guarded("Pause") {
        val now = clock()
        val bootedAt = now - SystemClock.elapsedRealtime()
        val since = core.pausedSince(maxOf(bootedAt, prefs.getLong("noticedAt", 0)))
        if (since != null) {
            prefs.edit().putBoolean("paused", true).putLong("pausedFrom", since).putLong("noticedAt", now).commit()
        }
    }

    fun reschedule() = change {}

    fun leftApp() {
        visible = false
        scope.launch { tellAboutOutboxNow() }
    }

    private val enterSync = EnterSync()

    /** True until the first screen of this process came up: a new process is a cold start. */
    private var freshProcess = true

    /**
     * The app came on the screen: a fresh start or a return from the background fetches all accounts now, unless
     * the lock the user chose is still on. A [coldStart] (also a new process) only keeps to the short lock.
     */
    fun enteredApp(coldStart: Boolean = false) {
        val cold = coldStart || freshProcess
        freshProcess = false
        val network = appContext.getSystemService(ConnectivityManager::class.java).activeNetwork != null
        val lock = core.settings.returnMinutes * 60_000L
        if (!enterSync.entered(clock(), network, lock, cold)) return
        accounts.accounts.value.map { it.id }
            .filter { !pauses.needsLogin(it) }
            .forEach { startFetch(it, replace = false, trigger = SyncTrigger.OPEN) }
    }

    fun stoppedApp(changingConfiguration: Boolean) = enterSync.stopped(changingConfiguration)

    fun returnedToApp() {
        visible = true
        refresh()
        scope.launch {
            noticePause()
            fetchNew()
            applyChanges()
        }
    }

    /** Fetches the accounts whose inbox was never fetched; each once, so that a failing one is left to the user. */
    private suspend fun fetchNew() = guarded("First fetch") {
        if (!visible || appContext.getSystemService(ConnectivityManager::class.java).activeNetwork == null) return@guarded
        accounts.accounts.value.map { it.id }
            .filter { !pauses.needsLogin(it) && neverFetched(it) }
            .filter { synchronized(fetches) { tried.add(it) } }
            .forEach { startFetch(it, replace = false, trigger = SyncTrigger.OPEN) }
    }

    private suspend fun neverFetched(id: String): Boolean {
        return mail.db.folderDao().folders(id).none { it.role == FolderRole.INBOX && it.syncedAt != null }
    }

    /** Goes on if the caller is cancelled. */
    suspend fun save(id: String, server: ServerSettings, password: String): SaveResult =
        scope.async {
            val ruleOnly = isRuleOnly(id, server, password)
            val result = try {
                saveAndReset(id, server, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Account not saved: ${e.javaClass.simpleName}")
                SaveResult.FAILED
            }
            if (result != SaveResult.PASSWORD_NEEDED && !ruleOnly) {
                syncer.report(id, null)
                applyChanges()
            }
            // Shows at once whether the login works.
            if (result == SaveResult.SAVED && !ruleOnly) {
                signedInAgain(id)
                startFetch(id, replace = true)
            }
            result
        }.await()

    private fun isRuleOnly(id: String, server: ServerSettings, password: String): Boolean {
        val known = accounts.find(id)?.server ?: return false
        return password.isEmpty() && server.pop3Rule != known.pop3Rule && server.copy(pop3Rule = known.pop3Rule) == known
    }

    /**
     * A change of the mailbox and the reset of its mail happen under the lock of the account, so that no fetch or
     * flush can use the new login with what the old server left (UIDs of actions, cursors). A fetch on the account is
     * given up first, because it uses the old login; the lock then waits for the others.
     */
    private suspend fun saveAndReset(id: String, server: ServerSettings, password: String): SaveResult {
        val known = accounts.find(id)?.server
        // Only the rule: no password, no new login, no fetch, and the server's numbers stay.
        if (isRuleOnly(id, server, password)) return logins.saveRule(id, server.pop3Rule)
        if (known == null || known.sameMailboxAs(server)) return logins.save(id, server, password)
        synchronized(fetches) { fetches[id] }?.cancel()
        return locks.withAccount(id) {
            val before = accounts.find(id)?.server
            // The numbers go first: a stop between the two steps leaves a forgotten mailbox with the old server, which
            // a retried save fixes, and never the new server with the old numbers. Without a password nothing is saved.
            if (password.isNotEmpty() && before != null && before.kind == AccountKind.POP3 && server.kind == AccountKind.POP3 &&
                !before.sameMailboxAs(server)
            ) {
                pop3Store.forgetServer(id)
            }
            val result = logins.save(id, server, password)
            resetIfChanged(id, before, accounts.find(id)?.server)
            result
        }
    }

    /**
     * A POP3 account that only changed server or user keeps its mails (the server's numbers are forgotten); every
     * other change of the mailbox starts from nothing. Call under the lock of the account.
     */
    private suspend fun resetIfChanged(id: String, before: ServerSettings?, after: ServerSettings?) {
        if (before == null || after == null || before.sameMailboxAs(after)) return
        if (before.kind == AccountKind.POP3 && after.kind == AccountKind.POP3) {
            pop3Store.forgetServer(id)
            return
        }
        store.resetAccount(id)
        if (before.kind == AccountKind.POP3) pop3Files.deleteAccount(id)
    }

    /** Goes on if the caller is cancelled. */
    suspend fun saveSignIn(id: String, server: ServerSettings): SaveResult =
        scope.async {
            val result = try {
                saveSignInAndReset(id, server)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Account not saved: ${e.javaClass.simpleName}")
                SaveResult.FAILED
            }
            if (result == SaveResult.SAVED) {
                syncer.report(id, null)
                applyChanges()
                signedInAgain(id)
                startFetch(id, replace = true)
            }
            result
        }.await()

    /** As [saveAndReset]: a login of another user resets the account, the same login renewed does not. */
    private suspend fun saveSignInAndReset(id: String, server: ServerSettings): SaveResult {
        val known = accounts.find(id)?.server
        if (known == null || known.sameMailboxAs(server)) return logins.saveSignIn(id, server)
        synchronized(fetches) { fetches[id] }?.cancel()
        return locks.withAccount(id) {
            val before = accounts.find(id)?.server
            val result = logins.saveSignIn(id, server)
            if (result == SaveResult.SAVED) resetIfChanged(id, before, accounts.find(id)?.server)
            result
        }
    }

    /** What the instant service does when the bell gives up; for tests. */
    internal suspend fun setIdle(id: String, idle: IdleSupport) = accounts.setIdle(id, idle)

    /** The IMAP login of the instant service; for tests. */
    internal suspend fun instantConfig(id: String) = logins.imap(id)

    fun googleAvailable() = googleApi.isAvailable()

    fun googleChooser(): Intent = googleApi.chooseAccountIntent()

    /** Throws [com.prudii.mail.mail.auth.GoogleAuthException]. */
    suspend fun googleAuthorize(email: String): GoogleGrant = googleApi.authorize(email)

    /** Throws [com.prudii.mail.mail.auth.GoogleAuthException]. */
    fun googleGrant(data: Intent?): GoogleGrant = googleApi.grantFrom(data)

    /** Throws [MicrosoftAuthException]. */
    suspend fun microsoftSignIn(activity: Activity, loginHint: String?): MicrosoftLogin =
        microsoft.signIn(activity, loginHint)

    /** True if the Outlook account has the IMAP right, or if that cannot be told right now. */
    suspend fun hasImapRight(id: String): Boolean =
        tokens.token(id, TokenUse.OUTLOOK_IMAP) != TokenResult.NeedsLogin

    /** Asks for the IMAP right; a granted right lets the bell try again at once. */
    suspend fun askForImap(id: String, activity: Activity): Boolean {
        val account = accounts.find(id) ?: return false
        if (account.server.kind != AccountKind.OUTLOOK) return false
        val login = try {
            microsoft.askForImap(activity, account.server.user)
        } catch (_: MicrosoftAuthException) {
            return false
        }
        // The user picked another account: its right does not help this one.
        if (login.loginId != account.server.loginId) {
            logins.forgetLogin(login.loginId)
            return false
        }
        bell.forget(id)
        accounts.setIdle(id, IdleSupport.UNKNOWN)
        applyChanges()
        return true
    }

    /** For "Sofort" on an Outlook account: asks if the IMAP right is missing. */
    suspend fun askForImapIfMissing(id: String, activity: Activity) {
        val account = accounts.find(id) ?: return
        if (account.server.kind != AccountKind.OUTLOOK || hasImapRight(id)) return
        askForImap(id, activity)
    }

    /** The user removes the account: a fetch that is still on ends first, so that no mail comes back. */
    fun delete(id: String) {
        synchronized(fetches) { fetches[id] }?.cancel()
        change { deleteNow(id) }
    }

    /** Name and colour of an account; the mirror hands both to the mail list. */
    fun setLook(id: String, displayName: String, color: Int) = change { accounts.setLook(id, displayName, color) }

    /** The accounts in this order; the list of the settings is the source, the mirror in the database follows it. */
    fun reorderAccounts(ids: List<String>) = change { accounts.reorder(ids) }

    /** Whether the accounts stand in another order than they were added. */
    val accountsReordered: Boolean get() = accounts.ordered

    /** The accounts in the order of adding. */
    fun resetAccountOrder() = change { accounts.resetOrder() }

    fun setPop3Rule(id: String, rule: Pop3Rule) = change { accounts.setPop3Rule(id, rule) }

    suspend fun waitingActions(id: String): Int = mail.db.pendingOpDao().waitingCount(id)

    /** Mails in the outbox and drafts with content that go with the account. */
    suspend fun unsentMails(id: String): Int {
        val db = mail.db
        val rows = db.outboxDao().ofAccount(id)
        // A SENT row is a mail that has arrived; only its copy in the Sent folder is not filed yet, which loses no mail.
        val mails = rows.count { it.state != OutboxState.SENT }
        val queued = rows.map { it.draftId }.toSet()
        val drafts = db.draftDao().ofAccount(id).count { draft ->
            draft.id !in queued && (
                draft.to.isNotEmpty() || draft.cc.isNotEmpty() || draft.bcc.isNotEmpty() || draft.subject.isNotBlank() ||
                    draft.text.isNotBlank() || db.draftDao().files(draft.id).isNotEmpty()
                )
        }
        return mails + drafts
    }

    /** The account and its ID go in one write; what is left is finished at the next start if this stops. */
    internal suspend fun deleteNow(id: String, begin: suspend (String) -> Unit = logins::delete) {
        // A send that is running ends first (or is cancelled after the wait); then nothing of the account is sent any more.
        try {
            outboxRunner.stop(id, sendWaitMillis)
        } catch (e: CancellationException) {
            // Cancelled while waiting: the account stays, so it is sent for again.
            outboxRunner.resume(id)
            throw e
        }
        try {
            begin(id)
        } catch (e: Exception) {
            // The account was not taken out of the list: it stays, and so does what it still has to send. The failure goes on
            // up to be logged like any failed change.
            if (accounts.find(id) != null) {
                outboxRunner.resume(id)
                wakeOutboxIfDue()
            }
            throw e
        }
        removeRest(id)
        // The account is gone, so no fetch announces for it again.
        notifier.forget(id)
        outboxNotifier.forget(id)
        settings.forget(id)
        signatures.forget(id)
        logins.finished(id)
        syncer.report(id, null)
    }

    /** Files and rows of an account that is gone. */
    private suspend fun removeRest(id: String) {
        // Under the lock of the account: a fetch that is still on has ended before the rows go.
        locks.withAccount(id) {
            removeOutboxFiles(id)
            parts.drop(mailIdsOf(id))
            pop3Files.deleteAccount(id)
            logins.stepDone("files")
            mirrorGate.delete(id)
            logins.stepDone("rows")
        }
    }

    /** Mail files of the outbox and the folders of the drafts of an account that is going. Rows follow with the account. */
    private suspend fun removeOutboxFiles(id: String) {
        for (row in mail.db.outboxDao().ofAccount(id)) File(outboxRoot, row.source).delete()
        for (draft in mail.db.draftDao().ofAccount(id)) File(draftsRoot, draft.id.toString()).deleteRecursively()
    }

    /**
     * At the start of the process, before the first fetch: ends the adding and deleting that a stop interrupted. Only
     * IDs that were marked are cleaned up. A missing account is never a reason: an account list that cannot be read
     * must not cost any mail.
     */
    suspend fun finishLeftovers() {
        if (!accounts.readable) return
        for ((id, loginId) in accounts.unfinished) {
            guarded("Leftovers") {
                // Found in the list: the adding was written whole, only the mark is left.
                if (accounts.find(id) == null) {
                    logins.dropSecrets(id, loginId)
                    removeRest(id)
                }
                logins.finished(id)
            }
        }
    }

    fun setMode(id: String, mode: SyncMode) = change { accounts.setMode(id, mode) }

    fun setWifiOnly(id: String, on: Boolean) = change { accounts.setWifiOnly(id, on) }

    /** What is on screen goes at once when it is switched off; the next fetch does not announce anything for this account. */
    fun setNotify(id: String, on: Boolean) {
        settings.setNotify(id, on)
        if (!on) notifier.cancelAccount(id)
    }

    fun setKeepAlive(on: Boolean) = change { core.settings.keepAlive = on }

    /** Saved at once, so the page reads the new values; the plan is made anew after it (the pace and the push depend on them). */
    fun setBattery(choices: BatteryChoices) {
        core.settings.run {
            coreFoldersOnly = choices.coreFoldersOnly
            restHours = choices.restHours
            extraMinutes = choices.extraMinutes
            returnMinutes = choices.returnMinutes
            slowerInPowerSave = choices.slowerInPowerSave
        }
        change { }
    }

    fun batteryChoices() = core.settings.let {
        BatteryChoices(it.coreFoldersOnly, it.restHours, it.extraMinutes, it.returnMinutes, it.slowerInPowerSave)
    }

    /** The user says so; Prudii cannot check it. */
    fun samsungStepDone() = change {
        prefs.edit {
            putBoolean("samsungDone", true)
            putBoolean("paused", false)
            remove("pausedFrom")
        }
    }

    /** Fetches now, due or not. Does nothing while such a fetch is running. */
    /** Accounts skipped on mobile data (Wi-Fi only), waiting for Wi-Fi. */
    fun waitingForWifi(): Set<String> = pauses.waitingForWifi()

    fun fetch(id: String) = startFetch(id, replace = false)

    /** With [replace], a running fetch is given up, because it still uses the old login. */
    private fun startFetch(id: String, replace: Boolean, onlyRest: Boolean = false, trigger: String = SyncTrigger.MANUAL) {
        val job = synchronized(fetches) {
            val running = fetches[id]
            if (running != null && !replace) return
            running?.cancel()
            if (!onlyRest) rest.remove(id)
            fetching.update { it + id }
            scope.launch(start = CoroutineStart.LAZY) {
                if (!onlyRest) {
                    // Left for Wi-Fi: no card, no outcome, nothing that waits for an end that does not come.
                    var held = false
                    guarded("Fetch") { held = core.runner.holdsForWifi(id, trigger) }
                    if (held) return@launch
                    // A fetch that is running should end although the app is left or swiped away.
                    core.keepAlive {
                        guarded("First fetch") { tracker.consider(id) }
                        fetchNow(id, trigger)
                        guarded("First fetch") { loadRest(id) }
                    }
                    return@launch
                }
                core.keepAlive { guarded("First fetch") { loadRest(id) } }
            }.also { fetches[id] = it }
        }
        job.invokeOnCompletion { ended(id, job) }
        job.start()
    }

    private fun ended(id: String, job: Job) = synchronized(fetches) {
        // Unless another one has taken its place.
        if (fetches.remove(id, job)) fetching.update { it - id }
    }

    /** A first fetch has more to load: while the app is on the screen, it goes on at once. */
    private fun goOn(id: String, gotFurther: Boolean): Boolean {
        synchronized(fetches) {
            if (!visible) {
                tried.remove(id)
                return false
            }
            rest[id] = gotFurther
        }
        startFetch(id, replace = false, onlyRest = true)
        return true
    }

    /** In parts, so that the other accounts get their turn in between. */
    private suspend fun loadRest(id: String) {
        val job = currentCoroutineContext().job
        var hadFullTime = false
        while (true) {
            val gotFurther = synchronized(fetches) {
                val more = rest.remove(id)
                if (more != null && !visible) tried.remove(id)
                // Under the lock, so that a run that ends now starts a new job instead of counting on this one.
                if (more == null || !visible) {
                    ended(id, job)
                    return
                }
                more
            }
            if (!gotFurther && hadFullTime) return syncer.report(id, FetchOutcome.TimedOut)
            // Maybe a part is too short for this connection.
            hadFullTime = !gotFurther
            val limit = if (gotFurther) PART_LIMIT_MILLIS else FETCH_LIMIT_MILLIS
            core.runner.runPart(id, SyncTrigger.MANUAL, limit)?.let { tellIfOnHold(id, it) }
        }
    }

    private suspend fun fetchNow(id: String, trigger: String) {
        val wakeLock = appContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prudii:manual")
        wakeLock.acquire(FETCH_LIMIT_MILLIS)
        try {
            guarded("Fetch") {
                val loginVersion = pauses.loginVersion(id)
                val inTime = withTimeoutOrNull(FETCH_LIMIT_MILLIS) {
                    tellIfOnHold(id, core.runner.runAccounts(setOf(id), trigger))
                    true
                }
                val sameLogin = accounts.find(id) != null && loginVersion == pauses.loginVersion(id)
                if (inTime == null && sameLogin) timeIsUp(id)
            }
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    /** The syncer cannot tell it if the time went by before its turn. */
    private suspend fun timeIsUp(id: String) {
        if (synchronized(fetches) { id in rest }) return
        if (!neverFetched(id) || !goOn(id, gotFurther = true)) syncer.report(id, FetchOutcome.TimedOut)
    }

    private fun tellIfOnHold(id: String, results: Map<String, SyncResult>) {
        val onHold = id !in results && !pauses.needsLogin(id) && accounts.find(id) != null
        if (onHold) syncer.report(id, FetchOutcome.Waiting)
    }

    /** Writes the sync log to the only folder that other apps can be let into. */
    suspend fun exportLog(): File = withContext(dispatcher) {
        val folder = File(appContext.cacheDir, "export").apply { mkdirs() }
        File(folder, "prudii-abrufe.csv").apply { writeText(log.csv()) }
    }

    private fun change(action: suspend () -> Unit) {
        scope.launch(inOrder) {
            guarded("Change", action)
            applyChanges()
        }
    }

    private suspend fun applyChanges() {
        guarded("Plan") { core.scheduler.reschedule() }
        refresh()
    }

    /** Only the type is logged: messages may contain addresses. */
    private suspend fun guarded(what: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$what failed: ${e.javaClass.simpleName}")
        }
    }
}
