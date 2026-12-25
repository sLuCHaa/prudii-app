package com.prudii.mail.accounts

import android.app.Activity
import android.content.Intent
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.pop3.Pop3Rule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import com.prudii.mail.data.SyncMode

class FakeAccountsHost : AccountsHost {
    val list = MutableStateFlow<List<AccountUi>>(emptyList())
    override val accounts: Flow<List<AccountUi>> = list
    val deviceState = MutableStateFlow(
        DeviceUi(
            online = true, notificationsAllowed = true, unrestricted = true, samsung = false, samsungDone = true,
            keepAlive = false, pause = null,
        ),
    )
    override val device: Flow<DeviceUi> = deviceState

    val modes = mutableListOf<Pair<String, SyncMode>>()
    val keepAlives = mutableListOf<Boolean>()
    var samsungDoneCalls = 0
    var refreshes = 0

    /** What the user does in the settings: runs when the device is read again. */
    var whileRefreshing: () -> Unit = {}
    val imapAsks = mutableListOf<String>()
    var imapGranted = true

    var google = true
    var result: SetupResult = SetupResult.Done
    var gate: CompletableDeferred<Unit>? = null
    val adds = mutableListOf<Triple<AccountDraft, String, Boolean>>()
    val googleAdds = mutableListOf<Pair<AccountDraft, String>>()
    val microsoftAdds = mutableListOf<Pair<AccountDraft, MicrosoftLogin>>()
    val existing = mutableSetOf<String>()

    var microsoftGate: CompletableDeferred<Unit>? = null
    var microsoftCalls = 0
    var microsoftError: Exception? = null
    var stepsBeforeGate: List<SetupStep> = listOf(SetupStep.FIND_SERVER)
    var login = MicrosoftLogin("login", "user@example.test")

    var authorizeGrant: GoogleGrant = GoogleGrant.Token("token")
    val consentResults = ArrayDeque<GoogleGrant>()

    override fun googleAvailable() = google

    override fun nextColor() = ACCOUNT_COLORS.first()

    override suspend fun add(draft: AccountDraft, password: String, smtpAnyway: Boolean, onStep: (SetupStep) -> Unit): SetupResult {
        adds += Triple(draft, password, smtpAnyway)
        stepsBeforeGate.forEach(onStep)
        gate?.await()
        return result
    }

    override suspend fun addGoogle(draft: AccountDraft, token: String, onStep: (SetupStep) -> Unit): SetupResult {
        googleAdds += draft to token
        gate?.await()
        return result
    }

    override suspend fun addMicrosoft(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult {
        microsoftAdds += draft to login
        gate?.await()
        return result
    }

    val agains = mutableListOf<Pair<String, String>>()
    val googleAgains = mutableListOf<Triple<String, String, String>>()
    val microsoftAgains = mutableListOf<Pair<String, MicrosoftLogin>>()
    val changes = mutableListOf<Changes>()

    data class Changes(
        val id: String,
        val user: String,
        val incoming: ServerDraft,
        val smtp: ServerDraft?,
        val password: String,
        val smtpAnyway: Boolean,
    )

    override suspend fun signInAgain(id: String, password: String): SetupResult {
        agains += id to password
        gate?.await()
        return result
    }

    override suspend fun googleAgain(id: String, email: String, token: String): SetupResult {
        googleAgains += Triple(id, email, token)
        gate?.await()
        return result
    }

    override suspend fun microsoftAgain(id: String, login: MicrosoftLogin): SetupResult {
        microsoftAgains += id to login
        gate?.await()
        return result
    }

    override suspend fun changeServers(
        id: String,
        user: String,
        incoming: ServerDraft,
        smtp: ServerDraft?,
        password: String,
        smtpAnyway: Boolean,
    ): SetupResult {
        changes += Changes(id, user, incoming, smtp, password, smtpAnyway)
        gate?.await()
        return result
    }

    override fun googleChooser() = Intent()

    override suspend fun googleAuthorize(email: String) = authorizeGrant

    override fun googleGrant(data: Intent?) = consentResults.removeFirst()

    override suspend fun microsoftSignIn(activity: Activity, loginHint: String?): MicrosoftLogin {
        microsoftCalls++
        microsoftGate?.await()
        microsoftError?.let { throw it }
        return login
    }

    override suspend fun exists(id: String) = id in existing

    val wifiOnly = mutableMapOf<String, Boolean>()

    override fun setWifiOnly(id: String, on: Boolean) {
        wifiOnly[id] = on
        list.value = list.value.map { if (it.id == id) it.copy(wifiOnly = on) else it }
    }

    val notifies = mutableListOf<Pair<String, Boolean>>()

    override fun setNotify(id: String, on: Boolean) {
        notifies += id to on
        list.value = list.value.map { if (it.id == id) it.copy(notify = if (on) NotifyUi.ON else NotifyUi.OFF) else it }
    }

    override fun setMode(id: String, mode: SyncMode) {
        modes += id to mode
        list.value = list.value.map { if (it.id == id) it.copy(mode = mode) else it }
    }

    override fun setKeepAlive(on: Boolean) {
        keepAlives += on
    }

    override fun samsungStepDone() {
        samsungDoneCalls++
        deviceState.value = deviceState.value.copy(samsungDone = true)
    }

    override fun refreshDevice() {
        refreshes++
        whileRefreshing()
    }

    override suspend fun askForImap(id: String, activity: Activity): Boolean {
        imapAsks += id
        return imapGranted
    }

    val looks = mutableListOf<Triple<String, String, Int>>()
    val rules = mutableListOf<Pair<String, Pop3Rule>>()
    val fetches = mutableListOf<String>()
    val removed = mutableListOf<String>()
    val waiting = mutableMapOf<String, Int>()

    override fun setLook(id: String, displayName: String, color: Int) {
        looks += Triple(id, displayName, color)
        list.value = list.value.map {
            if (it.id == id) it.copy(title = displayName.ifBlank { it.address }, color = color) else it
        }
    }

    override fun setPop3Rule(id: String, rule: Pop3Rule) {
        rules += id to rule
        list.value = list.value.map { if (it.id == id) it.copy(pop3Rule = rule) else it }
    }

    val senders = mutableMapOf<String, SenderDraft>()
    val senderSaves = mutableListOf<Pair<String, SenderDraft>>()

    override suspend fun sender(id: String): SenderDraft = senders[id] ?: SenderDraft()

    override fun setSender(id: String, sender: SenderDraft) {
        senders[id] = sender
        senderSaves += id to sender
    }

    val signatureHtmls = mutableMapOf<String, String>()

    override suspend fun signatureHtml(id: String): String? = signatureHtmls[id]

    override suspend fun setSignatureHtml(id: String, html: String?) {
        if (html == null) signatureHtmls.remove(id) else signatureHtmls[id] = html
    }

    override fun fetch(id: String) {
        fetches += id
    }

    override fun remove(id: String) {
        removed += id
        list.value = list.value.filterNot { it.id == id }
    }

    override suspend fun waitingActions(id: String) = waiting[id] ?: 0

    val unsent = mutableMapOf<String, Int>()

    var unsentFails = false
    override suspend fun unsentMails(id: String): Int = if (unsentFails) throw java.io.IOException("x") else unsent[id] ?: 0
}
