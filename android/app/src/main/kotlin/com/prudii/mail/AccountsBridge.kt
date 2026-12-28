package com.prudii.mail

import android.app.Activity
import android.content.Intent
import com.prudii.mail.account.FetchOutcome
import com.prudii.mail.accounts.AccountDraft
import com.prudii.mail.accounts.AccountUi
import com.prudii.mail.accounts.AccountsHost
import com.prudii.mail.accounts.DeviceUi
import com.prudii.mail.accounts.NotifyUi
import com.prudii.mail.accounts.SenderDraft
import com.prudii.mail.accounts.ServerDraft
import com.prudii.mail.accounts.SetupResult
import com.prudii.mail.accounts.SetupStep
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.sync.DeviceState
import com.prudii.mail.sync.SamsungBattery
import com.prudii.mail.sync.currentMinutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Connects the account screens with [AppSync]; it only passes things on. */
internal class AccountsBridge(
    private val sync: AppSync,
    online: Flow<Boolean>,
) : AccountsHost {
    /** Android's channels cannot be watched: counts up when the user may have come back from them. */
    private val returns = MutableStateFlow(0)

    override val accounts: Flow<List<AccountUi>> = combine(sync.states, sync.settings.changes, returns) { state, _, _ -> accountsIn(state) }
        .flowOn(Dispatchers.Default)

    override fun accountsNow() = accountsIn(sync.currentState())

    private fun accountsIn(state: AppState): List<AccountUi> {
        val device = sync.core.deviceState()
        return state.accounts.map { accountUi(it, device, notifyUi(it.account.id, state.notificationsAllowed)) }
    }

    private fun notifyUi(id: String, allowed: Boolean) = when {
        !allowed || sync.notifier.channelBlocked(id) -> NotifyUi.BLOCKED
        sync.settings.allNotificationsOff -> NotifyUi.ALL_OFF
        sync.settings.notify(id) -> NotifyUi.ON
        else -> NotifyUi.OFF
    }

    override val device: Flow<DeviceUi> = combine(sync.states, online) { state, online -> deviceIn(state, online) }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun deviceNow() = deviceIn(sync.currentState(), online = true)

    private fun deviceIn(state: AppState, online: Boolean) = DeviceUi(
        online = online,
        notificationsAllowed = state.notificationsAllowed,
        unrestricted = sync.core.deviceState().unrestricted,
        samsung = SamsungBattery.isSamsung(),
        samsungDone = !state.samsungStep,
        keepAlive = state.keepAlive,
        pause = state.pause,
    )

    override fun googleAvailable() = sync.googleAvailable()

    override fun nextColor() = sync.setup.nextColor()

    override suspend fun add(
        draft: AccountDraft, password: String, smtpAnyway: Boolean, onStep: (SetupStep) -> Unit,
    ): SetupResult = sync.setup.add(draft, password, smtpAnyway, onStep)

    override suspend fun addGoogle(draft: AccountDraft, token: String, onStep: (SetupStep) -> Unit): SetupResult =
        sync.setup.addGoogle(draft, token, onStep)

    override suspend fun addMicrosoft(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult =
        sync.setup.addMicrosoft(draft, login, onStep)

    override suspend fun signInAgain(id: String, password: String): SetupResult = sync.setup.signInAgain(id, password)

    override suspend fun googleAgain(id: String, email: String, token: String): SetupResult =
        sync.setup.googleAgain(id, email, token)

    override suspend fun microsoftAgain(id: String, login: MicrosoftLogin): SetupResult =
        sync.setup.microsoftAgain(id, login)

    override suspend fun changeServers(
        id: String,
        user: String,
        incoming: ServerDraft,
        smtp: ServerDraft?,
        password: String,
        smtpAnyway: Boolean,
    ): SetupResult = sync.setup.changeServers(id, user, incoming, smtp, password, smtpAnyway)

    override fun googleChooser(): Intent = sync.googleChooser()

    override suspend fun googleAuthorize(email: String): GoogleGrant = sync.googleAuthorize(email)

    override fun googleGrant(data: Intent?): GoogleGrant = sync.googleGrant(data)

    override suspend fun microsoftSignIn(activity: Activity, loginHint: String?): MicrosoftLogin =
        sync.microsoftSignIn(activity, loginHint)

    override suspend fun exists(id: String) = sync.setup.exists(id)

    override fun setMode(id: String, mode: SyncMode) = sync.setMode(id, mode)

    override fun setWifiOnly(id: String, on: Boolean) = sync.setWifiOnly(id, on)

    override fun setKeepAlive(on: Boolean) = sync.setKeepAlive(on)

    override fun samsungStepDone() = sync.samsungStepDone()

    override fun setNotify(id: String, on: Boolean) = sync.setNotify(id, on)

    override fun refreshDevice() {
        sync.refresh()
        returns.update { it + 1 }
    }

    override fun setLook(id: String, displayName: String, color: Int) = sync.setLook(id, displayName, color)

    override fun setPop3Rule(id: String, rule: Pop3Rule) = sync.setPop3Rule(id, rule)

    override suspend fun sender(id: String): SenderDraft =
        sync.settings.sender(id).let { SenderDraft(it.name, it.signature, it.onNew, it.onReply) }

    override suspend fun signatureHtml(id: String): String? = withContext(Dispatchers.IO) { sync.signatures.html(id) }

    override suspend fun setSignatureHtml(id: String, html: String?) = withContext(Dispatchers.IO) { sync.signatures.set(id, html) }

    override fun setSender(id: String, sender: SenderDraft) =
        sync.settings.setSender(id, SenderSettings(sender.name, sender.signature, sender.onNew, sender.onReply))

    override fun fetch(id: String) = sync.fetch(id)

    override fun remove(id: String) = sync.delete(id)

    override suspend fun waitingActions(id: String): Int = sync.waitingActions(id)

    override suspend fun unsentMails(id: String): Int = sync.unsentMails(id)

    override suspend fun askForImap(id: String, activity: Activity): Boolean = sync.askForImap(id, activity)
}

private fun accountUi(state: AccountState, device: DeviceState, notify: NotifyUi): AccountUi {
    val account = state.account
    val server = account.server
    return AccountUi(
        id = account.id, title = account.title, address = account.address, kind = server.kind,
        presetId = account.presetId, color = account.color ?: ACCOUNT_COLORS.first(), user = server.user,
        incoming = ServerDraft(server.host, server.port, server.security),
        smtp = account.smtp?.let { ServerDraft(it.host, it.port, it.security) },
        pop3Rule = server.pop3Rule, appPassword = server.appPassword, mode = account.mode,
        minutesNow = currentMinutes(account.schedule(), device), slower = state.slower, needsLogin = state.needsLogin, loginSince = state.loginSince,
        fetching = state.fetching, failing = state.outcome.isTrouble, failCause = (state.outcome as? FetchOutcome.Failed)?.cause, wifiOnly = account.wifiOnly,
        lastRunAt = account.lastRunAt, notify = notify,
    )
}
