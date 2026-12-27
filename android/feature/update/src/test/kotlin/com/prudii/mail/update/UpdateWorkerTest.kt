package com.prudii.mail.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

@RunWith(RobolectricTestRunner::class)
class UpdateWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val lenient = HostPolicy(setOf("localhost", "127.0.0.1"), requireHttps = false)

    @Before
    fun start() {
        server.start()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        context.getSharedPreferences("prudii_update", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun stop() = server.close()

    private fun checker() = UpdateChecker(OkHttpClient(), server.url("/m.json").toString(), 1, lenient)

    private fun offer() = server.enqueue(
        MockResponse.Builder().body("""{"versionCode":2,"versionName":"0.2.0","url":"https://github.com/a/b.apk","sha256":"$SHA","notes":""}""").build(),
    )

    private fun planned(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork("prudii-update-check").get().filter { !it.state.isFinished }

    @Test
    fun dailyCheckCanBeSwitchedOff() {
        val settings = UpdateSettings(context)
        UpdateScheduler.apply(context, true)
        assertEquals(1, planned().size)

        settings.checkDaily = false
        UpdateScheduler.apply(context, false)
        assertEquals(0, planned().size)

        var told = 0
        val result = runBlocking { DailyCheck(settings, ::checker) { told++ }.run() }
        assertNull(result)
        assertEquals(0, server.requestCount)
        assertEquals(0, told)
    }

    @Test
    fun noInstallWithoutTap() {
        offer()
        val told = mutableListOf<UpdateInfo>()
        val result = runBlocking { DailyCheck(UpdateSettings(context), ::checker) { told += it }.run() }
        assertNotNull(result)
        // One request: the manifest. The APK is never asked for, only a hint goes out.
        assertEquals(1, server.requestCount)
        assertEquals(1, told.size)

        // The same version is not announced twice.
        offer()
        runBlocking { DailyCheck(UpdateSettings(context), ::checker) { told += it }.run() }
        assertEquals(1, told.size)
    }

    @Test
    fun controllerLoadsOnlyAfterUpdate() {
        offer()
        val controller = UpdateController(::checker, UpdateDownloader(OkHttpClient(), context.cacheDir.resolve("u"), lenient) { java.io.ByteArrayOutputStream() },
            ApkInstaller(ApkVerifier("x") { null }, { 1 }, object : OutboxGate { override suspend fun awaitNoSending() {} }, object : InstallSessions {
                override fun canRequestInstalls() = true
                override fun permissionIntent() = android.content.Intent()
                override suspend fun install(file: java.io.File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit) = SessionStatus.Success
            }, "x"))
        runBlocking { controller.check() }
        assertEquals(1, server.requestCount)
        assertEquals(UpdateState.Available(UpdateInfo(2, "0.2.0", "https://github.com/a/b.apk", SHA, "")), controller.state.value)
    }

    private fun controller(settings: UpdateSettings, installed: Int = 1) = UpdateController(
        ::checker, UpdateDownloader(OkHttpClient(), context.cacheDir.resolve("u"), lenient) { java.io.ByteArrayOutputStream() },
        ApkInstaller(ApkVerifier("x") { null }, { 1 }, object : OutboxGate { override suspend fun awaitNoSending() {} }, object : InstallSessions {
            override fun canRequestInstalls() = true
            override fun permissionIntent() = android.content.Intent()
            override suspend fun install(file: java.io.File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit) = SessionStatus.Success
        }, "x"),
        { settings.found(installed) }, settings::setFound,
    )

    @Test
    fun dailyFindShowsOnThePage() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        // The page opens later: its controller starts with what the daily check found, and asks nothing.
        val page = controller(settings)
        assertEquals(UpdateState.Available(UpdateInfo(2, "0.2.0", "https://github.com/a/b.apk", SHA, "")), page.state.value)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun foundIsGoneAfterTheUpdate() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        assertNotNull(settings.found(1))
        assertNull(settings.found(2))
        // Gone for good, not only hidden.
        assertNull(settings.found(1))
        assertEquals(UpdateState.Idle, controller(settings, installed = 2).state.value)
    }

    @Test
    fun upToDateClearsTheKeptOffer() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        server.enqueue(MockResponse.Builder().body("""{"versionCode":1,"versionName":"0.1.0","url":"https://github.com/a/b.apk","sha256":"$SHA","notes":""}""").build())
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        assertNull(settings.found(1))
    }

    @Test
    fun noAnswerKeepsTheKeptOffer() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        server.enqueue(MockResponse.Builder().code(500).build())
        runBlocking { DailyCheck(settings, ::checker) {}.run() }
        assertNotNull(settings.found(1))
    }

    @Test
    fun manualCheckKeepsTheOfferForTheNextVisit() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { controller(settings).check() }
        assertNotNull(settings.found(1))
    }
}
