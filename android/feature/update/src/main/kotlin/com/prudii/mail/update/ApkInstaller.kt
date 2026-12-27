package com.prudii.mail.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withTimeoutOrNull

sealed interface InstallResult {
    /** Only seen if the app is still running after the install. */
    data object Done : InstallResult

    /** The user has to confirm, or (if [permission]) has to allow installing from this app first. */
    data class NeedsUserAction(val intent: Intent, val permission: Boolean = false) : InstallResult

    /** The user turned the system dialog down: nothing is wrong, the update can be offered again. */
    data object Cancelled : InstallResult

    /** [autoBlocker]: a Samsung phone, where the Auto Blocker is the usual cause. */
    data class Blocked(val autoBlocker: Boolean) : InstallResult

    data object Invalid : InstallResult

    /** The file is signed with another key than the installed app: Android would refuse it. */
    data object OtherCertificate : InstallResult
}

/** Waits until no mail is being sent: the install ends the process. */
interface OutboxGate {
    suspend fun awaitNoSending()
}

/** What the system said about a session. */
internal sealed interface SessionStatus {
    data object Success : SessionStatus
    data class Pending(val intent: Intent) : SessionStatus
    data class Failed(val code: Int) : SessionStatus
}

/** The part that talks to [PackageInstaller]; faked in tests. */
internal interface InstallSessions {
    fun canRequestInstalls(): Boolean
    fun permissionIntent(): Intent

    /** Opens a session, writes [file] and commits. Returns the first status; later ones go to [later]. */
    suspend fun install(file: File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit): SessionStatus
}

internal const val WAIT_LIMIT_MS = 10 * 60 * 1000L

class ApkInstaller internal constructor(
    private val verifier: ApkVerifier,
    private val installedVersionCode: () -> Long,
    private val outbox: OutboxGate,
    private val sessions: InstallSessions,
    private val manufacturer: String,
    private val waitLimitMs: Long = WAIT_LIMIT_MS,
) {
    constructor(context: Context, outbox: OutboxGate) : this(
        ApkVerifier(context),
        {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        },
        outbox,
        PackageInstallerSessions(context.applicationContext),
        Build.MANUFACTURER.orEmpty(),
    )

    private val laterResults = MutableSharedFlow<InstallResult>(extraBufferCapacity = 4)

    /** What happens after the first answer, for example the user cancels in the system dialog. */
    val later: SharedFlow<InstallResult> = laterResults

    suspend fun install(file: File, info: UpdateInfo): InstallResult {
        when (verifier.verdict(file, info, installedVersionCode())) {
            Verdict.OK -> {}
            Verdict.INVALID -> {
                file.delete()
                return InstallResult.Invalid
            }
            Verdict.OTHER_CERTIFICATE -> {
                file.delete()
                return InstallResult.OtherCertificate
            }
        }
        if (!sessions.canRequestInstalls()) return InstallResult.NeedsUserAction(sessions.permissionIntent(), permission = true)
        if (withTimeoutOrNull(waitLimitMs) { outbox.awaitNoSending() } == null) return InstallResult.Blocked(autoBlocker = false)
        // Asked once more right before the session starts: a mail may have gone into sending since the wait ended, and the install ends the process.
        if (withTimeoutOrNull(waitLimitMs) { outbox.awaitNoSending() } == null) return InstallResult.Blocked(autoBlocker = false)
        val status = try {
            sessions.install(file, userActionNotRequired = true) { laterResults.tryEmit(mapLater(it)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // The system refuses with these too, for example with too many open sessions or by a device policy.
            SessionStatus.Failed(PackageInstaller.STATUS_FAILURE)
        }
        return map(status)
    }

    /** True if the system would install now; false while "Unknown apps" is still off for this app. */
    fun canRequestInstalls(): Boolean = sessions.canRequestInstalls()

    /** After the user was asked, an abort is the user's answer, not the Auto Blocker. */
    private fun mapLater(status: SessionStatus): InstallResult =
        if (status is SessionStatus.Failed && status.code == PackageInstaller.STATUS_FAILURE_ABORTED) InstallResult.Cancelled else map(status)

    private fun map(status: SessionStatus): InstallResult = when (status) {
        SessionStatus.Success -> InstallResult.Done
        is SessionStatus.Pending -> InstallResult.NeedsUserAction(status.intent)
        is SessionStatus.Failed -> when (status.code) {
            PackageInstaller.STATUS_FAILURE_BLOCKED, PackageInstaller.STATUS_FAILURE_ABORTED ->
                InstallResult.Blocked(autoBlocker = manufacturer.equals("samsung", ignoreCase = true))
            else -> InstallResult.Invalid
        }
    }
}

internal class PackageInstallerSessions(private val context: Context) : InstallSessions {
    override fun canRequestInstalls() = context.packageManager.canRequestPackageInstalls()

    override fun permissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    override suspend fun install(file: File, userActionNotRequired: Boolean, later: (SessionStatus) -> Unit): SessionStatus {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= 31 && userActionNotRequired) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = try {
            installer.createSession(params)
        } catch (_: java.io.IOException) {
            return SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_STORAGE)
        }
        val first = CompletableDeferred<SessionStatus>()
        val action = "com.prudii.mail.update.RESULT.$id"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val status = when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_SUCCESS -> SessionStatus.Success
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val next = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (next == null) SessionStatus.Failed(PackageInstaller.STATUS_FAILURE) else SessionStatus.Pending(next)
                    }
                    else -> SessionStatus.Failed(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
                }
                if (!first.isCompleted) first.complete(status) else later(status)
                if (status !is SessionStatus.Pending) context.unregisterReceiver(this)
            }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("update.apk", 0, file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                // FLAG_MUTABLE: the system adds EXTRA_INTENT to this intent.
                val pending = PendingIntent.getBroadcast(
                    context, id, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pending.intentSender)
                committed = true
            }
        } catch (_: java.io.IOException) {
            if (!committed) return SessionStatus.Failed(PackageInstaller.STATUS_FAILURE_STORAGE)
        } finally {
            if (!committed) {
                runCatching { context.unregisterReceiver(receiver) }
                runCatching { installer.abandonSession(id) }
            }
        }
        return first.await()
    }
}
