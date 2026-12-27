package com.prudii.mail.update

import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

private class FakeSessions(var canRequest: Boolean = true, var status: SessionStatus = SessionStatus.Success) : InstallSessions {
    var opened = 0
    override fun canRequestInstalls() = canRequest
    override fun permissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
    override suspend fun install(file: File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit): SessionStatus {
        opened++
        return status
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ApkInstallerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val info = UpdateInfo(2, "0.2.0", "https://github.com/x", "0".repeat(64), "")
    private val ready = object : OutboxGate { override suspend fun awaitNoSending() {} }

    private fun file() = temp.newFile().apply { writeText("apk") }

    private fun installer(
        sessions: FakeSessions,
        gate: OutboxGate = ready,
        valid: Boolean = true,
        maker: String = "Google",
    ) = ApkInstaller(
        ApkVerifier("com.prudii.mail") { if (valid) ArchiveInfo("com.prudii.mail", 9) else null },
        { 1 }, gate, sessions, maker,
    ).let { it }

    // The verifier compares the hash too: give it the right one.
    private fun withHash(file: File) = info.copy(sha256 = sha256Of(file))

    @Test
    fun waitsWhileSending() = runTest {
        val release = CompletableDeferred<Unit>()
        val sessions = FakeSessions()
        val gate = object : OutboxGate { override suspend fun awaitNoSending() = release.await() }
        val f = file()
        val result = async { installer(sessions, gate).install(f, withHash(f)) }
        runCurrent()
        assertEquals(0, sessions.opened)
        release.complete(Unit)
        assertEquals(InstallResult.Done, result.await())
        assertEquals(1, sessions.opened)
    }

    @Test
    fun sendingThatStartsAfterTheWaitHoldsTheSessionBack() = runTest {
        val release = CompletableDeferred<Unit>()
        var asked = 0
        val gate = object : OutboxGate {
            // Free the first time; by the second a mail is going out.
            override suspend fun awaitNoSending() { if (++asked > 1) release.await() }
        }
        val sessions = FakeSessions()
        val f = file()
        val result = async { installer(sessions, gate).install(f, withHash(f)) }
        runCurrent()
        assertEquals(2, asked)
        assertEquals(0, sessions.opened)
        release.complete(Unit)
        assertEquals(InstallResult.Done, result.await())
        assertEquals(1, sessions.opened)
    }

    @Test
    fun waitingTooLongBlocksAndKeepsTheFile() = runTest {
        val sessions = FakeSessions()
        val gate = object : OutboxGate { override suspend fun awaitNoSending() = awaitCancellation() }
        val f = file()
        val result = async { installer(sessions, gate).install(f, withHash(f)) }
        advanceTimeBy(WAIT_LIMIT_MS + 1)
        assertEquals(InstallResult.Blocked(autoBlocker = false), result.await())
        assertTrue(f.exists())
        assertEquals(0, sessions.opened)
    }

    @Test
    fun invalidFileNeverReachesSession() = runTest {
        val sessions = FakeSessions()
        val f = file()
        assertEquals(InstallResult.Invalid, installer(sessions, valid = false).install(f, withHash(f)))
        assertFalse(f.exists())
        assertEquals(0, sessions.opened)
    }

    @Test
    fun otherCertificateNeverReachesSession() = runTest {
        val sessions = FakeSessions()
        val f = file()
        val verifier = ApkVerifier("com.prudii.mail", { setOf("aa") }) { ArchiveInfo("com.prudii.mail", 9, setOf("bb")) }
        val installer = ApkInstaller(verifier, { 1 }, ready, sessions, "Google")
        assertEquals(InstallResult.OtherCertificate, installer.install(f, withHash(f)))
        assertFalse(f.exists())
        assertEquals(0, sessions.opened)
    }

    @Test
    fun abortShowsAutoBlockerHint() = runTest {
        for (code in listOf(PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED)) {
            val f = file()
            val samsung = installer(FakeSessions(status = SessionStatus.Failed(code)), maker = "samsung").install(f, withHash(f))
            assertEquals(InstallResult.Blocked(autoBlocker = true), samsung)
            val other = installer(FakeSessions(status = SessionStatus.Failed(code)), maker = "Google").install(f, withHash(f))
            assertEquals(InstallResult.Blocked(autoBlocker = false), other)
        }
        val f = file()
        assertEquals(InstallResult.Invalid, installer(FakeSessions(status = SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_INVALID))).install(f, withHash(f)))
    }

    @Test
    fun firstTimePermissionAndLaterSilent() = runTest {
        val f = file()
        val first = installer(FakeSessions(canRequest = false))
        val result = first.install(f, withHash(f))
        assertTrue(result is InstallResult.NeedsUserAction)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, (result as InstallResult.NeedsUserAction).intent.action)
        assertTrue(f.exists())

        val sessions = FakeSessions(canRequest = true, status = SessionStatus.Success)
        assertEquals(InstallResult.Done, installer(sessions).install(f, withHash(f)))
        assertEquals(1, sessions.opened)
    }

    @Test
    fun pendingUserActionGivesTheIntent() = runTest {
        val f = file()
        val confirm = Intent("confirm")
        val result = installer(FakeSessions(status = SessionStatus.Pending(confirm))).install(f, withHash(f))
        assertEquals(InstallResult.NeedsUserAction(confirm), result)
    }

    @Test
    fun refusalOfTheSystemIsAResult() = runTest {
        for (e in listOf(SecurityException("policy"), IllegalStateException("too many sessions"))) {
            val sessions = object : InstallSessions {
                override fun canRequestInstalls() = true
                override fun permissionIntent() = Intent()
                override suspend fun install(file: File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit) = throw e
            }
            val f = file()
            val installer = ApkInstaller(ApkVerifier("com.prudii.mail") { ArchiveInfo("com.prudii.mail", 9) }, { 1 }, ready, sessions, "Google")
            assertEquals(InstallResult.Invalid, installer.install(f, withHash(f)))
        }
    }

    @Test
    fun failedWriteLeavesNoSession() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val missing = File(temp.root, "missing.apk")
        val status = PackageInstallerSessions(context).install(missing, userActionNotRequired = true) {}
        assertEquals(SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_STORAGE), status)
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
        assertTrue(shadowOf(context).registeredReceivers.none { r -> r.intentFilter.actionsIterator().asSequence().any { "update.RESULT" in it } })
    }

    @Test
    fun silentUpdatePermissionIsDeclared() {
        val context = RuntimeEnvironment.getApplication()
        @Suppress("DEPRECATION")
        val asked = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertTrue("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION" in asked)
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in asked)
    }

    @Test
    fun cancelledCheckCanBeRepeated() = runTest {
        val controller = UpdateController(
            { throw CancellationException("left") },
            UpdateDownloader(OkHttpClient(), temp.root), installer(FakeSessions()),
        )
        assertTrue(runCatching { controller.check() }.exceptionOrNull() is CancellationException)
        assertEquals(UpdateState.Idle, controller.state.value)
    }
}
