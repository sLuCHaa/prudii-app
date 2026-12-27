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
        val result = runBlocking { DailyCheck(settings, ::checker) { told++; true }.run() }
        assertNull(result)
        assertEquals(0, server.requestCount)
        assertEquals(0, told)
    }

    @Test
    fun noInstallWithoutTap() {
        offer()
        val told = mutableListOf<UpdateInfo>()
        val result = runBlocking { DailyCheck(UpdateSettings(context), ::checker) { told += it; true }.run() }
        assertNotNull(result)
        // One request: the manifest. The APK is never asked for, only a hint goes out.
        assertEquals(1, server.requestCount)
        assertEquals(1, told.size)

        // The same version is not announced twice.
        offer()
        runBlocking { DailyCheck(UpdateSettings(context), ::checker) { told += it; true }.run() }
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
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        // The page opens later: its controller starts with what the daily check found, and asks nothing.
        val page = controller(settings)
        assertEquals(UpdateState.Available(UpdateInfo(2, "0.2.0", "https://github.com/a/b.apk", SHA, "")), page.state.value)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun foundIsGoneAfterTheUpdate() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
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
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        server.enqueue(MockResponse.Builder().body("""{"versionCode":1,"versionName":"0.1.0","url":"https://github.com/a/b.apk","sha256":"$SHA","notes":""}""").build())
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertNull(settings.found(1))
    }

    @Test
    fun noAnswerKeepsTheKeptOffer() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        server.enqueue(MockResponse.Builder().code(500).build())
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertNotNull(settings.found(1))
    }

    @Test
    fun manualCheckKeepsTheOfferForTheNextVisit() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { controller(settings).check() }
        assertNotNull(settings.found(1))
    }

    @Test
    fun mutedVersionIsToldLater() {
        offer()
        val settings = UpdateSettings(context)
        // Notifications are off: the hint did not appear, so the version does not count as told.
        runBlocking { DailyCheck(settings, ::checker) { false }.run() }
        assertEquals(0, settings.toldVersion)
        assertNotNull(settings.found(1))

        // Notifications are back: the next check tells it, once.
        offer()
        val told = mutableListOf<UpdateInfo>()
        runBlocking { DailyCheck(settings, ::checker) { told += it; true }.run() }
        assertEquals(1, told.size)
        assertEquals(2, settings.toldVersion)
    }

    @Test
    fun noteOpensUpdates() {
        val shadow = org.robolectric.Shadows.shadowOf(context.packageManager)
        val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        shadow.addResolveInfoForIntent(launcher, android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply { packageName = context.packageName; name = "com.prudii.mail.MainActivity" }
        })
        val intent = openUpdatesIntent(context)!!
        assertEquals(true, intent.getBooleanExtra(EXTRA_OPEN_UPDATES, false))
        // The word `MainActivity` reads (EXTRA_OPEN_UPDATES there) is this one.
        assertEquals("openUpdates", EXTRA_OPEN_UPDATES)
        assertEquals("com.prudii.mail.MainActivity", intent.component?.className)
    }

    @Test
    fun updatedNoteOnce() {
        val settings = UpdateSettings(context)
        val told = mutableListOf<String>()
        val note = UpdatedNote(settings) { told += it }
        note.run(1, "0.1.0")
        assertEquals("first start: nothing was updated", emptyList<String>(), told)
        note.run(1, "0.1.0")
        note.run(2, "0.2.0")
        assertEquals(listOf("0.2.0"), told)
        // A second start with the same version, and a start with an older one, say nothing.
        note.run(2, "0.2.0")
        note.run(1, "0.1.0")
        assertEquals(listOf("0.2.0"), told)
    }

    @Test
    fun updatedRemovesTheLoadedFile() {
        val settings = UpdateSettings(context)
        var cleaned = 0
        val note = UpdatedNote(settings, { cleaned++ }) {}
        note.run(1, "0.1.0")
        note.run(1, "0.1.0")
        note.run(2, "0.2.0")
        assertEquals("only when the version rose", 2, cleaned)
        note.run(2, "0.2.0")
        assertEquals(2, cleaned)
    }

    @Test
    fun laterHidesOnlyThisVersion() {
        offer()
        val settings = UpdateSettings(context)
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertEquals(2, settings.shownOffer(1)?.versionCode)
        settings.laterVersion = 2
        assertNull(settings.shownOffer(1))
        // The offer itself stays for the page "Updates".
        assertNotNull(settings.found(1))
        // A newer version is offered again.
        server.enqueue(MockResponse.Builder().body("""{"versionCode":3,"versionName":"0.3.0","url":"https://github.com/a/b.apk","sha256":"$SHA","notes":""}""").build())
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertEquals(3, settings.shownOffer(1)?.versionCode)
    }

    @Test
    fun checkRemembersWhenItGotAnAnswer() {
        var now = 1_000L
        val settings = UpdateSettings(context) { now }
        assertNull(settings.lastCheck)
        // No answer: no time.
        server.enqueue(MockResponse.Builder().code(500).build())
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertNull(settings.lastCheck)
        offer()
        now = 5_000L
        runBlocking { DailyCheck(settings, ::checker) { true }.run() }
        assertEquals(5_000L, settings.lastCheck)
    }
}
