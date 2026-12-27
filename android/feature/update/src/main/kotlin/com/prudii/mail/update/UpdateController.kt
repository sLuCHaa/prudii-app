package com.prudii.mail.update

import android.content.Intent
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where the manual check and update stand. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState

    /** The manifest could not be had or read: not the same as [UpToDate]. */
    data object CheckFailed : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val done: Long, val total: Long, val versionName: String = "") : UpdateState
    data object Installing : UpdateState
    data class Action(val intent: Intent) : UpdateState
    data class Blocked(val autoBlocker: Boolean) : UpdateState
    data class Failed(val kind: UpdateException.Kind?) : UpdateState
}

/**
 * The steps the user taps through: check, then (only after a tap) download and install. Nothing happens on its own
 * beyond the check.
 */
class UpdateController internal constructor(
    private val checker: () -> UpdateChecker,
    private val downloader: UpdateDownloader,
    private val installer: ApkInstaller,
    /** The offer the daily check left behind (null: none, or it is installed already). */
    private val loadFound: () -> UpdateInfo? = { null },
    private val saveFound: (UpdateInfo?) -> Unit = {},
    /** A check got an answer; the page shows when. */
    private val checked: () -> Unit = {},
) {
    companion object {
        fun create(context: android.content.Context, outbox: OutboxGate): UpdateController {
            val settings = UpdateSettings(context)
            return UpdateController(
                { UpdateChecker(sharedClient, UPDATE_MANIFEST_URL, currentVersionCode(context)) },
                UpdateDownloader(sharedClient, File(context.cacheDir, "updates")),
                ApkInstaller(context, outbox),
                { settings.found(currentVersionCode(context)) },
                settings::setFound,
                settings::checked,
            )
        }
    }

    private val mutable = MutableStateFlow<UpdateState>(loadFound()?.let(UpdateState::Available) ?: UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutable

    suspend fun check() {
        if (mutable.value is UpdateState.Checking || mutable.value is UpdateState.Downloading || mutable.value is UpdateState.Installing) return
        mutable.value = UpdateState.Checking
        try {
            mutable.value = when (val result = checker().check()) {
                is CheckResult.Newer -> {
                    checked()
                    saveFound(result.info)
                    UpdateState.Available(result.info)
                }
                CheckResult.UpToDate -> {
                    checked()
                    saveFound(null)
                    UpdateState.UpToDate
                }
                CheckResult.Unreachable -> UpdateState.CheckFailed
            }
        } catch (e: CancellationException) {
            mutable.value = UpdateState.Idle
            throw e
        }
    }

    /** The verified file that waits for the system: kept while the user is away granting "Unknown apps". */
    private class Ready(val file: File, val info: UpdateInfo)

    @Volatile
    private var ready: Ready? = null

    @Volatile
    private var waitingForPermission = false

    /** The user tapped "Update". Only valid after [check] found something. */
    suspend fun update() {
        val info = (mutable.value as? UpdateState.Available)?.info ?: return
        try {
            val kept = ready?.takeIf { it.info.sha256 == info.sha256 && it.file.isFile }
            val file = if (kept != null) kept.file else {
                ready = null
                mutable.value = UpdateState.Downloading(0, -1, info.versionName)
                downloader.download(info) { done, total -> mutable.value = UpdateState.Downloading(done, total, info.versionName) }
            }
            ready = Ready(file, info)
            install(file, info)
        } catch (e: CancellationException) {
            mutable.value = UpdateState.Available(info)
            throw e
        } catch (e: UpdateException) {
            ready = null
            mutable.value = UpdateState.Failed(e.kind)
        }
    }

    private suspend fun install(file: File, info: UpdateInfo) {
        waitingForPermission = false
        mutable.value = UpdateState.Installing
        show(installer.install(file, info), info)
    }

    private fun show(result: InstallResult, info: UpdateInfo?) {
        mutable.value = when (result) {
            InstallResult.Done -> {
                ready = null
                UpdateState.Idle
            }
            is InstallResult.NeedsUserAction -> {
                waitingForPermission = result.permission
                UpdateState.Action(result.intent)
            }
            is InstallResult.Blocked -> UpdateState.Blocked(result.autoBlocker)
            InstallResult.Cancelled -> offer(info)
            InstallResult.Invalid -> {
                ready = null
                UpdateState.Failed(null)
            }
            InstallResult.OtherCertificate -> {
                ready = null
                UpdateState.Failed(UpdateException.Kind.OTHER_CERTIFICATE)
            }
        }
    }

    private fun offer(info: UpdateInfo?): UpdateState = (info ?: loadFound())?.let(UpdateState::Available) ?: UpdateState.Idle

    /**
     * The user is back on the page. Waiting for "Unknown apps": with the permission the verified file is installed
     * without loading it again, without it the offer is shown again. Otherwise only an offer the daily check left is
     * picked up. A running load, install or system dialog is not touched, and the offer is never dropped.
     */
    suspend fun settle() {
        val now = mutable.value
        when {
            now is UpdateState.Action && waitingForPermission -> {
                val waiting = ready
                if (waiting == null || !waiting.file.isFile) {
                    waitingForPermission = false
                    mutable.value = offer(waiting?.info)
                } else if (!installer.canRequestInstalls()) {
                    waitingForPermission = false
                    mutable.value = UpdateState.Available(waiting.info)
                } else if (mutable.compareAndSet(now, UpdateState.Installing)) {
                    try {
                        install(waiting.file, waiting.info)
                    } catch (e: CancellationException) {
                        mutable.value = UpdateState.Available(waiting.info)
                        throw e
                    }
                }
            }
            // After a failed load only the network is the user's to retry: the offer is shown again.
            now is UpdateState.Idle || now is UpdateState.UpToDate || now is UpdateState.CheckFailed ||
                (now is UpdateState.Failed && now.kind == UpdateException.Kind.NETWORK) ->
                loadFound()?.let { mutable.compareAndSet(now, UpdateState.Available(it)) }
        }
    }

    /** Follows what the system says after its first answer, for example that the user cancelled its dialog. Never returns. */
    suspend fun observe() {
        installer.later.collect { result ->
            if (mutable.value is UpdateState.Action && !waitingForPermission) show(result, ready?.info)
        }
    }
}
