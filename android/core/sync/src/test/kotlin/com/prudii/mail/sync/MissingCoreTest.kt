package com.prudii.mail.sync

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** With an application that is no [SyncCoreProvider], everything ends without a crash. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MissingCoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun receiversDoNothing() {
        for (receiver in listOf(SyncAlarmReceiver(), InstantAlarmReceiver(), RescheduleReceiver())) {
            receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        }
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun servicesStopAtOnce() {
        for (type in listOf(SyncBurstService::class.java, InstantSyncService::class.java)) {
            val service = Robolectric.buildService(type).create().startCommand(0, 1).get()
            assertNotNull(shadowOf(service).lastForegroundNotification)
            assertTrue(shadowOf(service).isStoppedBySelf)
        }
    }

    @Test
    fun watchdogSucceeds() = runTest {
        val worker = TestListenableWorkerBuilder<WatchdogWorker>(app).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
    }
}
