package com.prudii.mail.proto

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.prudii.mail.AccountMirrorGate
import com.prudii.mail.MailCore
import com.prudii.mail.R
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountInfo
import com.prudii.mail.data.db.AccountMirror
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.openDatabase
import com.prudii.mail.sync.MailActions
import kotlinx.coroutines.delay
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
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
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.GraphClient
import com.prudii.mail.mail.graph.OkHttpGraphClient
import com.prudii.mail.mail.graph.OutlookBell
import com.prudii.mail.mail.graph.PrefsGraphStateStore
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapActions
import com.prudii.mail.mail.imap.ImapSyncer
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.PrefsPop3StateStore
import com.prudii.mail.mail.pop3.SocketPop3Client
import com.prudii.mail.sync.InstantSync
import com.prudii.mail.sync.SamsungBattery
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.sync.SyncCore
import com.prudii.mail.sync.SyncLog
import com.prudii.mail.sync.SyncPauseStore
import com.prudii.mail.sync.SyncTrigger
import com.prudii.mail.sync.planSync
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Includes waiting for a run in progress. */
private const val FETCH_LIMIT_MILLIS = 90_000L

data class AccountState(
    val account: ProtoAccount,
    /** Why the account runs slower than chosen; null if it does not. */
    val slower: SlowReason?,
    val needsLogin: Boolean,
    /** When the login was refused; null if that is not known. */
    val loginSince: Long?,
    val outcome: FetchOutcome?,
    val fetching: Boolean,
)

data class ProtoState(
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
class ProtoSync(
    context: Context,
    imapClient: ImapClient = AngusImapClient(),
    pop3Client: Pop3Client = SocketPop3Client(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Must allow blocking calls. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val googleApi: GoogleAuthApi = PlayGoogleAuthApi(context),
    microsoftApi: MicrosoftAuthApi = MsalMicrosoftAuthApi(context, R.raw.msal_config),
    graph: GraphClient = OkHttpGraphClient(clock),
    database: AppDatabase = openDatabase(context),
) {
    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Keeps quick changes in the order of the taps. */
    private val inOrder = dispatcher.limitedParallelism(1)
    private val prefs = context.getSharedPreferences("proto-settings", Context.MODE_PRIVATE)

    private val accounts = ProtoAccountStore(context)
    private val log = SyncLog(context, clock)
    private val pauses = SyncPauseStore(context, clock)
    private val pop3States = PrefsPop3StateStore(context)
    private val graphStates = PrefsGraphStateStore(context)
    private val bell = BellState(context)
    private val microsoft = MicrosoftAuth(microsoftApi)
    private val tokens = AccountTokens(
        find = { id -> accounts.find(id)?.server?.let { TokenAccount(it.kind, it.user, it.loginId) } },
        google = GoogleAuth(googleApi),
        microsoft = microsoft,
    )
    private val logins = AccountLogins(
        accounts, CredentialStore(context), pauses, pop3States, graphStates, bell, tokens, microsoft,
    )
    private val locks = AccountLocks()
    private val store = MailStore(database)
    private val mirrorGate = AccountMirrorGate(AccountMirror(database)) {
        accounts.accounts.value.map { AccountInfo(it.id, it.server.kind, it.server.user) }
    }

    /** Set while the app is on the screen; then a first fetch that is not finished goes on at once. */
    @Volatile private var visible = false
    private val syncer: AccountSyncer = AccountSyncer(
        accounts, logins, imapClient, pop3Client, pop3States, pauses, log, clock,
        tokens, graph, graphStates, bell, database, store, locks, mirrorGate,
    ) { id ->
        if (visible) scope.launch { core.runner.runAccounts(setOf(id), SyncTrigger.MANUAL) }
    }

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
        syncer = ImapSyncer(imapClient, { logins.imap(it) }, store, database, clock) {},
        locks = locks,
        clock = clock,
        onResult = { id, result, version ->
            if (result == SyncResult.NeedsLogin) {
                pauses.loginRejected(id, version)
                syncer.report(id, FetchOutcome.LoginRejected)
            }
        },
        loginVersion = pauses::loginVersion,
        needsLogin = pauses::needsLogin,
    )

    init {
        scope.launch {
            accounts.accounts.collect { guarded("Mirror") { mirrorGate.syncAll() } }
        }
    }

    /** The IMAP client of the instant service: for Outlook the bell, which never pauses the account. */
    internal val instantClient = OutlookBell(imapClient, bell, clock)

    val core: SyncCore = SyncCore(
        context = context,
        accounts = accounts,
        syncer = syncer,
        instantService = InstantSync(context, instantClient, logins::imap),
        clock = clock,
        dispatcher = dispatcher,
        log = log,
        pauses = pauses,
    )

    /** The running fetches by hand; also guards changes of [fetching]. */
    private val fetches = HashMap<String, Job>()
    private val fetching = MutableStateFlow<Set<String>>(emptySet())

    /** Counts up when something without its own flow may have changed. */
    private val refreshes = MutableStateFlow(0)

    val states: Flow<ProtoState> =
        combine(accounts.accounts, syncer.outcomes, fetching, refreshes) { _, _, _, _ -> currentState() }

    fun currentState(): ProtoState {
        val accounts = accounts.accounts.value
        val device = core.deviceState()
        val slower = planSync(accounts.map { it.schedule() }, device).slower
        return ProtoState(
            accounts = accounts.map {
                AccountState(
                    account = it,
                    slower = slower[it.id],
                    needsLogin = pauses.needsLogin(it.id),
                    loginSince = pauses.loginSince(it.id),
                    outcome = syncer.outcomes.value[it.id],
                    fetching = it.id in fetching.value,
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
    }

    fun returnedToApp() {
        visible = true
        refresh()
        scope.launch {
            noticePause()
            applyChanges()
        }
    }

    /** Goes on if the caller is cancelled. */
    suspend fun save(id: String, server: ServerSettings, password: String): SaveResult =
        scope.async {
            val result = try {
                saveAndReset(id, server, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Account not saved: ${e.javaClass.simpleName}")
                SaveResult.FAILED
            }
            if (result != SaveResult.PASSWORD_NEEDED) {
                syncer.report(id, null)
                applyChanges()
            }
            // Shows at once whether the login works.
            if (result == SaveResult.SAVED) startFetch(id, replace = true)
            result
        }.await()

    /**
     * A change of the mailbox and the reset of its mail happen under the lock of the account, so that no fetch or
     * flush can use the new login with what the old server left (UIDs of actions, cursors). A fetch on the account is
     * given up first, because it uses the old login; the lock then waits for the others.
     */
    private suspend fun saveAndReset(id: String, server: ServerSettings, password: String): SaveResult {
        val known = accounts.find(id)?.server
        if (known == null || known.sameMailboxAs(server)) return logins.save(id, server, password)
        synchronized(fetches) { fetches[id] }?.cancel()
        return locks.withAccount(id) {
            val before = accounts.find(id)?.server
            val result = logins.save(id, server, password)
            val after = accounts.find(id)?.server
            if (before != null && after != null && !before.sameMailboxAs(after)) store.resetAccount(id)
            result
        }
    }

    /** Goes on if the caller is cancelled. */
    suspend fun saveSignIn(id: String, server: ServerSettings): SaveResult =
        scope.async {
            val result = try {
                logins.saveSignIn(id, server)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Account not saved: ${e.javaClass.simpleName}")
                SaveResult.FAILED
            }
            if (result == SaveResult.SAVED) {
                syncer.report(id, null)
                applyChanges()
                startFetch(id, replace = true)
            }
            result
        }.await()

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

    fun delete(id: String) = change {
        logins.delete(id)
        // Under the lock of the account: a fetch that is still on has ended before the rows go.
        locks.withAccount(id) { mirrorGate.delete(id) }
        syncer.report(id, null)
    }

    fun setMode(id: String, mode: SyncMode) = change { accounts.setMode(id, mode) }

    fun setKeepAlive(on: Boolean) = change { core.settings.keepAlive = on }

    /** The user says so; Prudii cannot check it. */
    fun samsungStepDone() = change {
        prefs.edit {
            putBoolean("samsungDone", true)
            putBoolean("paused", false)
            remove("pausedFrom")
        }
    }

    /** Fetches now, due or not. Does nothing while such a fetch is running. */
    fun fetch(id: String) = startFetch(id, replace = false)

    /** With [replace], a running fetch is given up, because it still uses the old login. */
    private fun startFetch(id: String, replace: Boolean) {
        val job = synchronized(fetches) {
            val running = fetches[id]
            if (running != null && !replace) return
            running?.cancel()
            fetching.update { it + id }
            scope.launch(start = CoroutineStart.LAZY) { fetchNow(id) }.also { fetches[id] = it }
        }
        job.invokeOnCompletion {
            synchronized(fetches) {
                // Unless another one has taken its place.
                if (fetches.remove(id, job)) fetching.update { it - id }
            }
        }
        job.start()
    }

    private suspend fun fetchNow(id: String) {
        val wakeLock = appContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prudii:manual")
        wakeLock.acquire(FETCH_LIMIT_MILLIS)
        try {
            guarded("Fetch") {
                val loginVersion = pauses.loginVersion(id)
                val inTime = withTimeoutOrNull(FETCH_LIMIT_MILLIS) {
                    val results = core.runner.runAccounts(setOf(id), SyncTrigger.MANUAL)
                    val onHold = id !in results && !pauses.needsLogin(id) && accounts.find(id) != null
                    if (onHold) syncer.report(id, FetchOutcome.Waiting)
                    true
                }
                // The syncer cannot tell it if the time went by before its turn.
                val sameLogin = accounts.find(id) != null && loginVersion == pauses.loginVersion(id)
                if (inTime == null && sameLogin) syncer.report(id, FetchOutcome.TimedOut)
            }
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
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
