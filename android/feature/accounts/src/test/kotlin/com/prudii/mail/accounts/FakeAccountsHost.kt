package com.prudii.mail.accounts

import android.app.Activity
import android.content.Intent
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftLogin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

class FakeAccountsHost : AccountsHost {
    val list = MutableStateFlow<List<AccountUi>>(emptyList())
    override val accounts: Flow<List<AccountUi>> = list
    override val device: Flow<DeviceUi> = emptyFlow()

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
}
