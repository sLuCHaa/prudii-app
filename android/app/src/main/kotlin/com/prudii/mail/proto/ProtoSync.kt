package com.prudii.mail.proto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.PrefsImapStateStore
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
)

/** Everything behind the test screen. Lives as long as the process, so its work does too. */
class ProtoSync(
    context: Context,
    imapClient: ImapClient = AngusImapClient(),
    pop3Client: Pop3Client = SocketPop3Client(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Must allow blocking calls. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Keeps quick changes in the order of the taps. */
    private val inOrder = dispatcher.limitedParallelism(1)
    private val prefs = context.getSharedPreferences("proto-settings", Context.MODE_PRIVATE)

    private val accounts = ProtoAccountStore(context)
    private val log = SyncLog(context, clock)
    private val pauses = SyncPauseStore(context)
    private val imapStates = PrefsImapStateStore(context)
    private val pop3States = PrefsPop3StateStore(context)
    private val logins =
        AccountLogins(accounts, CredentialStore(context), pauses, imapStates, pop3States)
    private val syncer = AccountSyncer(
        accounts, logins, imapClient, pop3Client, imapStates, pop3States, pauses, log, clock,
    )

    val core = SyncCore(
        context = context,
        accounts = accounts,
        syncer = syncer,
        instantService = InstantSync(context, imapClient, logins::imap),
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
        )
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
        if (core.wasPaused(maxOf(bootedAt, prefs.getLong("noticedAt", 0)))) {
            prefs.edit().putBoolean("paused", true).putLong("noticedAt", now).commit()
        }
    }

    fun reschedule() = change {}

    fun returnedToApp() {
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
                logins.save(id, server, password)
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

    fun delete(id: String) = change {
        logins.delete(id)
        syncer.report(id, null)
    }

    fun setMode(id: String, mode: SyncMode) = change { accounts.setMode(id, mode) }

    fun setKeepAlive(on: Boolean) = change { core.settings.keepAlive = on }

    /** The user says so; Prudii cannot check it. */
    fun samsungStepDone() = change {
        prefs.edit {
            putBoolean("samsungDone", true)
            putBoolean("paused", false)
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
