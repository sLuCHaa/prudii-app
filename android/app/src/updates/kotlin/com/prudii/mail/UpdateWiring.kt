package com.prudii.mail

import android.content.Context
import com.prudii.mail.settings.UpdateFailure
import com.prudii.mail.settings.UpdateHost
import com.prudii.mail.settings.UpdateUi
import com.prudii.mail.update.OutboxGate
import com.prudii.mail.update.UpdateController
import com.prudii.mail.update.UpdateException
import com.prudii.mail.update.UpdateScheduler
import com.prudii.mail.update.UpdateSettings
import com.prudii.mail.update.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal fun updateHost(context: Context, sync: AppSync): UpdateHost? =
    if (BuildConfig.UPDATES) UpdateBridge(context.applicationContext, sync) else null

/**
 * Plans the daily check (or removes it) according to the switch; safe on every start. Only the
 * release app updates itself: in the other build types an already planned job is deleted.
 */
internal fun scheduleUpdateCheck(context: Context) =
    UpdateScheduler.apply(context, BuildConfig.UPDATES && UpdateSettings(context).checkDaily)

/** Connects the update module with the settings page; it only passes things on. */
private class UpdateBridge(private val context: Context, sync: AppSync) : UpdateHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = UpdateSettings(context)

    private val gate = object : OutboxGate {
        override suspend fun awaitNoSending() {
            while (sync.isSendingNow()) delay(2_000)
        }
    }

    private val controller = UpdateController.create(context, gate)

    init {
        scope.launch { controller.observe() }
    }

    override val versionName: String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    override val checkDaily = MutableStateFlow(settings.checkDaily)

    override val state: StateFlow<UpdateUi> = controller.state.map(::ui).stateIn(scope, SharingStarted.Eagerly, UpdateUi.Idle)

    private fun language(): String = context.resources.configuration.locales[0].language

    private fun ui(state: UpdateState): UpdateUi = when (state) {
        UpdateState.Idle -> UpdateUi.Idle
        UpdateState.Checking -> UpdateUi.Checking
        UpdateState.UpToDate -> UpdateUi.UpToDate
        UpdateState.CheckFailed -> UpdateUi.CheckFailed
        is UpdateState.Available -> UpdateUi.Available(state.info.versionName, state.info.notesFor(language()), state.info.size)
        is UpdateState.Downloading -> UpdateUi.Downloading(state.done, state.total)
        UpdateState.Installing -> UpdateUi.Installing
        is UpdateState.Action -> UpdateUi.Action(state.intent)
        is UpdateState.Blocked -> UpdateUi.Blocked(state.autoBlocker)
        is UpdateState.Failed -> UpdateUi.Failed(
            when (state.kind) {
                UpdateException.Kind.OUT_OF_SPACE, UpdateException.Kind.STORAGE -> UpdateFailure.SPACE
                UpdateException.Kind.BAD_HASH, UpdateException.Kind.TOO_LARGE, null -> UpdateFailure.INVALID
                UpdateException.Kind.NETWORK -> UpdateFailure.NETWORK
                UpdateException.Kind.OTHER_CERTIFICATE -> UpdateFailure.CERTIFICATE
            },
        )
    }

    override fun setCheckDaily(on: Boolean) {
        settings.checkDaily = on
        checkDaily.value = on
        UpdateScheduler.apply(context, on)
    }

    override fun check() {
        scope.launch { controller.check() }
    }

    override fun update() {
        scope.launch { controller.update() }
    }

    override fun settle() {
        scope.launch { controller.settle() }
    }
}
