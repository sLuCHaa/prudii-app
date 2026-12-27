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
    data class Downloading(val done: Long, val total: Long) : UpdateState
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
                    saveFound(result.info)
                    UpdateState.Available(result.info)
                }
                CheckResult.UpToDate -> {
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

    /** The user tapped "Update". Only valid after [check] found something. */
    suspend fun update() {
        val info = (mutable.value as? UpdateState.Available)?.info ?: return
        var file: File? = null
        try {
            mutable.value = UpdateState.Downloading(0, -1)
            file = downloader.download(info) { done, total -> mutable.value = UpdateState.Downloading(done, total) }
            mutable.value = UpdateState.Installing
            mutable.value = when (val result = installer.install(file, info)) {
                InstallResult.Done -> UpdateState.Idle
                is InstallResult.NeedsUserAction -> UpdateState.Action(result.intent)
                is InstallResult.Blocked -> UpdateState.Blocked(result.autoBlocker)
                InstallResult.Invalid -> UpdateState.Failed(null)
                InstallResult.OtherCertificate -> UpdateState.Failed(UpdateException.Kind.OTHER_CERTIFICATE)
            }
        } catch (e: CancellationException) {
            mutable.value = UpdateState.Available(info)
            throw e
        } catch (e: UpdateException) {
            mutable.value = UpdateState.Failed(e.kind)
        }
    }

    /** The user got back from the system dialog: the file may be tried again, so go back to the offer. */
    fun reset() {
        mutable.value = UpdateState.Idle
    }
}
