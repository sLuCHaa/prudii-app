package com.prudii.mail.update

import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class FlowSessions(var canRequest: Boolean = false, var status: SessionStatus = SessionStatus.Success) : InstallSessions {
    var opened = 0
    var later: (SessionStatus) -> Unit = {}
    override fun canRequestInstalls() = canRequest
    override fun permissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
    override suspend fun install(file: File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit): SessionStatus {
        opened++
        this.later = later
        return status
    }
}

/** The way from the offer through the download to the system, with the user leaving and coming back. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UpdateFlowTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val payload = ByteArray(50_000) { (it % 251).toByte() }
    private val lenient = HostPolicy(setOf("localhost", "127.0.0.1"), requireHttps = false)

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private val info get() = UpdateInfo(2, "0.2.0", server.url("/a.apk").toString(), sha256Of(temp.newFile().apply { writeBytes(payload) }), "")

    private fun controller(sessions: FlowSessions, offer: UpdateInfo): UpdateController {
        server.enqueue(MockResponse.Builder().body(Buffer().write(payload)).build())
        val installer = ApkInstaller(
            ApkVerifier("com.prudii.mail") { ArchiveInfo("com.prudii.mail", 9) }, { 1 },
            object : OutboxGate { override suspend fun awaitNoSending() {} }, sessions, "Google",
        )
        val downloader = UpdateDownloader(OkHttpClient(), File(temp.root, "updates"), lenient) { it.outputStream() }
        return UpdateController({ error("no check here") }, downloader, installer, { offer }, {})
    }

    @Test
    fun permissionThenInstallsWithoutSecondDownload() = runTest {
        val sessions = FlowSessions(canRequest = false)
        val offer = info
        val controller = controller(sessions, offer)
        controller.update()
        val action = controller.state.value as UpdateState.Action
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, action.intent.action)

        // Back from the settings with the permission: the verified file goes on, nothing is loaded again.
        sessions.canRequest = true
        controller.settle()
        assertEquals(UpdateState.Idle, controller.state.value)
        assertEquals(1, sessions.opened)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun returnWithoutPermissionOffersAgain() = runTest {
        val sessions = FlowSessions(canRequest = false)
        val offer = info
        val controller = controller(sessions, offer)
        controller.update()
        controller.settle()
        assertEquals(UpdateState.Available(offer), controller.state.value)
        assertEquals(0, sessions.opened)

        // The offer is still there and a second tap does not load again.
        controller.update()
        assertTrue(controller.state.value is UpdateState.Action)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancelInSystemDialogOffersAgain() = runTest {
        val sessions = FlowSessions(canRequest = true, status = SessionStatus.Pending(Intent("confirm")))
        val offer = info
        val controller = controller(sessions, offer)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.observe() }
        controller.update()
        assertTrue(controller.state.value is UpdateState.Action)

        // Coming back to the page while the dialog is up changes nothing.
        controller.settle()
        assertTrue(controller.state.value is UpdateState.Action)

        sessions.later(SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_ABORTED))
        assertEquals(UpdateState.Available(offer), controller.state.value)
        // The file is still there: no second download.
        controller.update()
        assertEquals(1, server.requestCount)
    }

    @Test
    fun blockedLaterIsBlocked() = runTest {
        val sessions = FlowSessions(canRequest = true, status = SessionStatus.Pending(Intent("confirm")))
        val controller = controller(sessions, info)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.observe() }
        controller.update()
        sessions.later(SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_BLOCKED))
        assertEquals(UpdateState.Blocked(autoBlocker = false), controller.state.value)
    }

    @Test
    fun settleNeverDropsTheOffer() = runTest {
        val offer = info
        val controller = controller(FlowSessions(), offer)
        assertEquals(UpdateState.Available(offer), controller.state.value)
        controller.settle()
        assertEquals(UpdateState.Available(offer), controller.state.value)
    }

    @Test
    fun offerComesBackAfterNetworkFailure() = runTest {
        val offer = info
        val controller = controller(FlowSessions(), offer)
        server.close()
        controller.update()
        assertEquals(UpdateState.Failed(UpdateException.Kind.NETWORK), controller.state.value)

        // The user comes back to the page: the offer is there again, to try once more.
        controller.settle()
        assertEquals(UpdateState.Available(offer), controller.state.value)
    }
}
