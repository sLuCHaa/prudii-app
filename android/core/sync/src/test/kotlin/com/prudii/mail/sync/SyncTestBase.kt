package com.prudii.mail.sync

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

internal const val START = 1_800_000_000_000L
internal const val MIN = 60_000L

class TestApp : Application(), SyncCoreProvider {
    override lateinit var syncCore: SyncCore
}

class FakeAccountStore : AccountStore {
    private val accounts = linkedMapOf<String, AccountSchedule>()
    var losesRuns = false

    /** Runs before every read; may throw or hang. */
    var beforeRead: suspend () -> Unit = {}

    fun put(
        id: String,
        mode: SyncMode = SyncMode.EVERY_5,
        lastRunAt: Long? = null,
        kind: AccountKind = AccountKind.IMAP,
        wifiOnly: Boolean = false,
    ) {
        accounts[id] = AccountSchedule(id, kind, mode, IdleSupport.UNKNOWN, lastRunAt, wifiOnly)
    }

    override suspend fun schedules(): List<AccountSchedule> {
        beforeRead()
        return accounts.values.toList()
    }

    override suspend fun markRun(id: String, at: Long) {
        if (!losesRuns) accounts[id] = accounts.getValue(id).copy(lastRunAt = at)
    }

    override suspend fun setIdle(id: String, idle: IdleSupport) {
        accounts[id] = accounts.getValue(id).copy(idle = idle)
    }
}

class FakeSyncer : MailSyncer {
    val calls = mutableListOf<String>()
    val scopes = mutableListOf<FetchScope>()
    var onSync: suspend (String) -> SyncResult = { SyncResult.Ok(0) }

    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult {
        calls += accountId
        scopes += scope
        return onSync(accountId)
    }
}

/** Keeps WorkManager from running the real watchdog in the background of a test. */
private class IdleWorkerFactory : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker = object : Worker(appContext, workerParameters) {
        override fun doWork() = Result.success()
    }
}

/** The clock follows the virtual time of [testScope]; nothing waits in real time. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class)
abstract class SyncTestBase {
    protected val testScope = TestScope(StandardTestDispatcher())
    protected val store = FakeAccountStore()
    protected val syncer = FakeSyncer()
    protected val app: TestApp get() = ApplicationProvider.getApplicationContext()
    protected val core: SyncCore get() = app.syncCore
    protected val now: Long get() = START + testScope.testScheduler.currentTime
    protected val plans = mutableListOf<SyncPlan>()

    @Before
    fun setUpCore() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder()
                .setExecutor { it.run() }
                .setTaskExecutor { it.run() }
                .setWorkerFactory(IdleWorkerFactory())
                .build(),
        )
        exempt(true)
        app.syncCore = newCore()
    }

    @After
    fun closeWorkDatabase() = WorkManagerTestInitHelper.closeWorkDatabase()

    /** A second core stands for a new process. */
    protected fun newCore(
        instantService: InstantServiceControl = InstantServiceControl { plans += it },
        context: Context = app,
    ) = SyncCore(
        context = context,
        accounts = store,
        syncer = syncer,
        instantService = instantService,
        clock = { now },
        dispatcher = StandardTestDispatcher(testScope.testScheduler),
    )

    protected fun exempt(value: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(app.packageName, value)
    }

    protected val alarms: List<ShadowAlarmManager.ScheduledAlarm>
        get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    protected val alarmTimes: List<Long> get() = alarms.map { it.triggerAtMs }

    protected val watchdogs: List<WorkInfo>
        get() = WorkManager.getInstance(app).getWorkInfosForUniqueWork(WATCHDOG_WORK).get()
            .filter { !it.state.isFinished }

    protected val loggedResults: List<String> get() = core.log.entries().map { it.result }
}
