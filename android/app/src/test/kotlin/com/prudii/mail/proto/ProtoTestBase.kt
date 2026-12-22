package com.prudii.mail.proto

import android.app.AlarmManager
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.prudii.mail.PrudiiApp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.pop3.Pop3Client
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.pop3.Pop3Security
import java.time.Duration
import java.util.concurrent.Executor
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

internal val IMAP = ServerSettings(AccountKind.IMAP, "imap.test", 993, Pop3Security.TLS, "anna")
internal val POP3 = ServerSettings(AccountKind.POP3, "pop.test", 995, Pop3Security.TLS, "bert")

class FakeImap : ImapClient {
    val configs = mutableListOf<ImapConfig>()
    var answer: suspend () -> FolderState = { FolderState(uidValidity = 1, uidNext = 5, messages = 4) }

    override suspend fun inboxState(config: ImapConfig): FolderState {
        configs += config
        return answer()
    }

    override fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit>,
    ): Flow<IdleEvent> = flow { awaitCancellation() }
}

class FakePop3 : Pop3Client {
    val configs = mutableListOf<Pop3Config>()
    var answer: suspend () -> Pop3Listing = { Pop3Listing.Uidls(listOf("a"), null) }

    override suspend fun list(config: Pop3Config): Pop3Listing {
        configs += config
        return answer()
    }
}

/** The real app without a network. Everything runs at once, on the calling thread. */
class TestPrudiiApp : PrudiiApp() {
    val imap = FakeImap()
    val pop3 = FakePop3()
    var now = START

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
        ProtoSync(this, imap, pop3, { now }, Executor { it.run() }.asCoroutineDispatcher())
}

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
    protected val sync: ProtoSync get() = app.sync

    @After
    fun closeWorkDatabase() = WorkManagerTestInitHelper.closeWorkDatabase()

    protected fun save(
        id: String,
        server: ServerSettings = IMAP,
        password: String = PASSWORD,
    ): SaveResult = runBlocking { sync.save(id, server, password) }

    protected fun addAccount(id: String, server: ServerSettings = IMAP) =
        assertEquals(SaveResult.SAVED, save(id, server))

    protected fun account(id: String, of: ProtoSync = sync): AccountState =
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
