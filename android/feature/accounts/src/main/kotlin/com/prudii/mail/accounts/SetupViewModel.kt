package com.prudii.mail.accounts

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.GoogleAuthException
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.GoogleTrouble
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Keep
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class SetupNotice { PASSWORD_LOST, BROWSER_LOST }

/** A message on the fetch and device pages. */
enum class DeviceNote { SETTINGS_MISSING, IMAP_FAILED }

sealed interface SetupProblem {
    data class Failed(val result: SetupResult) : SetupProblem

    data class Google(val trouble: GoogleTrouble, val code: Int?) : SetupProblem

    /** Google asked for consent a third time. */
    data object GoogleAskedAgain : SetupProblem

    data class Microsoft(val trouble: MicrosoftTrouble, val code: String?) : SetupProblem
}

data class SetupState(
    val page: SetupPage = SetupPage.PROVIDER,
    val form: SetupForm = SetupForm(),
    /** Only in memory; never saved. */
    val password: String = "",
    val busy: Boolean = false,
    val step: SetupStep? = null,
    val problem: SetupProblem? = null,
    /** Fields to mark. */
    val errors: Set<SetupField> = emptySet(),
    val notice: SetupNotice? = null,
    /** Google wants this opened; call [SetupViewModel.consentLaunched] afterwards. */
    val consent: PendingIntent? = null,
    /** What the user chose on the fetch page; null until then (the account's own setting counts). */
    val mode: SyncMode? = null,
    val deviceNote: DeviceNote? = null,
    /** Android does not ask for the notification right any more: only the settings are left. */
    val notificationsBlocked: Boolean = false,
    /** The last page is done: the route closes. */
    val finished: Boolean = false,
) {
    /** Only a failing outgoing server can be skipped. */
    val canConnectAnyway: Boolean
        get() = when (val p = problem) {
            is SetupProblem.Failed -> when (val r = p.result) {
                is SetupResult.Refused -> r.part == ServerPart.OUTGOING
                is SetupResult.Trouble -> r.part == ServerPart.OUTGOING
                else -> false
            }
            else -> false
        }

    override fun toString() = "SetupState(redacted)"
}

internal fun SetupResult.fieldMarks(): Set<SetupField> {
    val result = this
    fun hostOf(part: ServerPart) = if (part == ServerPart.INCOMING) SetupField.HOST else SetupField.SMTP_HOST
    fun portOf(part: ServerPart) = if (part == ServerPart.INCOMING) SetupField.PORT else SetupField.SMTP_PORT
    val login = setOf(SetupField.ADDRESS, SetupField.PASSWORD)
    return when (result) {
        is SetupResult.Refused -> login
        is SetupResult.Trouble -> when (val r = result.result) {
            is CheckResult.LoginRefused -> login
            is CheckResult.Failed -> when (r.trouble) {
                ConnectionTrouble.HOST_NOT_FOUND -> setOf(hostOf(result.part))
                ConnectionTrouble.UNREACHABLE, ConnectionTrouble.INSECURE, ConnectionTrouble.NO_ENCRYPTION ->
                    setOf(hostOf(result.part), portOf(result.part))
                ConnectionTrouble.SERVER -> emptySet()
            }
            else -> emptySet()
        }
        is SetupResult.AlreadyThere -> setOf(SetupField.ADDRESS)
        SetupResult.PasswordNeeded -> setOf(SetupField.PASSWORD)
        else -> emptySet()
    }
}

private const val PAGE = "page"
private const val FORM = "form"
private const val ID = "id"
private const val STOP_MILLIS = 5_000L

class SetupViewModel(
    private val host: AccountsHost,
    private val saved: SavedStateHandle,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    /** Made once per setup, so that saving twice cannot make two accounts. */
    private val id: String = saved.get<String>(ID) ?: newId().also { saved[ID] = it }
    private val restored = saved.get<String>(PAGE) != null

    private val _state = MutableStateFlow(initial())
    val state: StateFlow<SetupState> = _state.asStateFlow()

    private var welcome = false
    private var job: Job? = null
    private var googleEmail: String? = null
    private var consentRounds = 0
    private var advancing: Job? = null

    /** The user went to a settings page and has not come back yet. */
    private var waiting = false

    /** The account being set up, as the account list shows it. */
    val account: StateFlow<AccountUi?> = host.accounts.map { list -> list.find { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), null)

    val device: StateFlow<DeviceUi?> = host.device.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), null)

    /** The servers the typed password was meant for. */
    private var passwordFor: Pair<String?, String?>? = null

    init {
        persist(_state.value)
        viewModelScope.launch {
            if (restored) {
                if (host.exists(id)) update { it.copy(page = SetupPage.FETCH, notice = null) }
            } else {
                welcome = host.accounts.first().isEmpty()
                if (welcome && _state.value.page == SetupPage.PROVIDER && _state.value.form.presetId == null) {
                    update { it.copy(page = SetupPage.WELCOME) }
                }
            }
        }
    }

    private fun initial(): SetupState {
        val page = saved.get<String>(PAGE)?.let(SetupPage::valueOf)
            ?: return SetupState(form = SetupForm(color = host.nextColor()))
        val form = saved.get<ArrayList<String>>(FORM)?.let(SetupForm::fromSaved) ?: SetupForm()
        val lost = !form.browser && form.presetId != null
        return when (page) {
            SetupPage.BROWSER -> SetupState(SetupPage.PROVIDER, form, notice = SetupNotice.BROWSER_LOST)
            SetupPage.CHECK -> SetupState(
                form.path(false).let { it[it.indexOf(page) - 1] }, form,
                notice = SetupNotice.PASSWORD_LOST.takeIf { lost },
            )
            SetupPage.SIGN_IN, SetupPage.SERVERS, SetupPage.POP3_RULE ->
                SetupState(page, form, notice = SetupNotice.PASSWORD_LOST.takeIf { lost })
            else -> SetupState(page, form)
        }
    }

    private fun update(change: (SetupState) -> SetupState) {
        val next = _state.updateAndGet(change)
        persist(next)
    }

    private inline fun MutableStateFlow<SetupState>.updateAndGet(change: (SetupState) -> SetupState): SetupState {
        while (true) {
            val old = value
            val new = change(old)
            if (compareAndSet(old, new)) return new
        }
    }

    private fun persist(state: SetupState) {
        saved[PAGE] = state.page.name
        saved[FORM] = state.form.toSaved()
    }

    private fun edit(vararg fields: SetupField, change: (SetupForm) -> SetupForm) =
        update { it.copy(form = change(it.form), errors = it.errors - fields.toSet()) }

    fun choose(presetId: String) {
        update { s ->
            var form = s.form.withPreset(presetId).copy(
                address = s.form.address, user = s.form.user, userEdited = s.form.userEdited,
                displayName = s.form.displayName, color = s.form.color,
            )
            if (presetId == "google" && !host.googleAvailable()) form = form.copy(appPassword = true)
            s.copy(form = form, errors = emptySet(), problem = null, notice = null, page = form.path(welcome).let {
                it[it.indexOf(SetupPage.PROVIDER) + 1]
            })
        }
    }

    fun setKind(kind: AccountKind) = edit(SetupField.HOST, SetupField.PORT) { it.withKind(kind) }

    fun setAddress(text: String) = edit(SetupField.ADDRESS, SetupField.USER) { it.withAddress(text) }

    fun setPassword(text: String) =
        update { it.copy(password = text, errors = it.errors - SetupField.PASSWORD, notice = null) }

    fun setUser(text: String) = edit(SetupField.USER) { it.withUser(text) }

    fun setDisplayName(text: String) = edit { it.copy(displayName = text) }

    fun setColor(color: Int?) = edit { it.copy(color = color) }

    fun setHost(text: String) {
        edit(SetupField.HOST) { it.copy(host = text) }
        forgetPasswordIfServersChanged()
    }

    fun setPort(text: String) = edit(SetupField.PORT) { it.copy(port = text) }

    fun setSecurity(security: MailSecurity) = edit(SetupField.PORT) { it.withSecurity(security) }

    fun setSmtpHost(text: String) {
        edit(SetupField.SMTP_HOST) { it.copy(smtpHost = text) }
        forgetPasswordIfServersChanged()
    }

    fun setSmtpPort(text: String) = edit(SetupField.SMTP_PORT) { it.copy(smtpPort = text) }

    fun setSmtpSecurity(security: MailSecurity) = edit(SetupField.SMTP_PORT) { it.withSmtpSecurity(security) }

    fun setKeep(keep: Pop3Keep) = edit(SetupField.DAYS) { it.withKeep(keep) }

    fun setDays(text: String) = edit(SetupField.DAYS) { it.withDaysText(text) }

    fun setWithLocal(value: Boolean) = edit { it.withWithLocal(value) }

    /** Gmail with an app password, or the browser again. */
    fun useAppPassword(on: Boolean) = edit { it.copy(appPassword = on) }.also {
        update { s -> s.copy(page = s.page) }
    }

    private fun forgetPasswordIfServersChanged() {
        val was = passwordFor ?: return
        val form = _state.value.form
        if (was != (SetupForm.cleanHost(form.host) to SetupForm.cleanHost(form.smtpHost))) {
            passwordFor = null
            update { it.copy(password = "") }
        }
    }

    private fun fieldsOf(page: SetupPage): Set<SetupField> = when (page) {
        SetupPage.SIGN_IN -> setOf(SetupField.ADDRESS, SetupField.USER)
        SetupPage.SERVERS -> setOf(
            SetupField.HOST, SetupField.PORT, SetupField.USER, SetupField.SMTP_HOST, SetupField.SMTP_PORT,
        )
        SetupPage.POP3_RULE -> setOf(SetupField.DAYS)
        else -> emptySet()
    }

    /**
     * To the next page; the last page of the form starts the check.
     * [wide]: the manual way shows access and servers on one page, so the page of the servers is skipped.
     */
    fun next(wide: Boolean = false) {
        val s = _state.value
        if (s.page.isDevicePage()) {
            advance()
            return
        }
        if (job?.isActive == true) return
        val joined = wide && s.form.manual && s.page == SetupPage.SIGN_IN
        val path = s.form.path(welcome).let { if (joined) it - SetupPage.SERVERS else it }
        val target = path.getOrNull(path.indexOf(s.page) + 1) ?: return
        if (s.page == SetupPage.BROWSER || s.page == SetupPage.CHECK || s.page == SetupPage.FETCH) return
        val fields = fieldsOf(s.page) + passwordField(s.page) +
            if (wide && s.form.manual && s.page == SetupPage.SERVERS) fieldsOf(SetupPage.SIGN_IN) + SetupField.PASSWORD else emptySet()
        val checked = if (joined) fieldsOf(SetupPage.SERVERS) + fields else fields
        if (target == SetupPage.CHECK) {
            connect()
            return
        }
        val wrong = (s.form.errors() + passwordMissing(s)).intersect(checked)
        if (wrong.isNotEmpty()) {
            update { it.copy(errors = wrong) }
            return
        }
        update { it.copy(page = target, errors = emptySet(), problem = null) }
    }

    /** Gmail: the password page instead of the browser, or back. Only the form changes for other providers. */
    fun switchToAppPassword(on: Boolean) {
        useAppPassword(on)
        update { s ->
            val page = when {
                on && s.page == SetupPage.BROWSER -> SetupPage.SIGN_IN
                !on && s.page == SetupPage.SIGN_IN && s.form.browser -> SetupPage.BROWSER
                else -> s.page
            }
            s.copy(page = page, problem = null, errors = emptySet())
        }
    }

    private fun passwordField(page: SetupPage) = if (page == SetupPage.SIGN_IN) setOf(SetupField.PASSWORD) else emptySet()

    private fun passwordMissing(s: SetupState) =
        if (!s.form.browser && s.form.cleanPassword(s.password).isEmpty()) setOf(SetupField.PASSWORD) else emptySet()

    /** False: leave the setup. */
    fun back(): Boolean {
        val s = _state.value
        if (s.page != SetupPage.FETCH && s.page.isDevicePage()) {
            // The account is saved: going back skips the step.
            advance()
            return true
        }
        val path = s.form.path(welcome)
        val index = path.indexOf(s.page)
        if (index <= 0 || s.page == SetupPage.FETCH) return false
        job?.cancel()
        job = null
        update {
            it.copy(
                page = path[index - 1], busy = false, step = null, problem = null, errors = emptySet(), consent = null,
            )
        }
        return true
    }

    fun connect() {
        if (job?.isActive == true) return
        val s = _state.value
        if (s.form.browser) return
        val errors = s.form.errors() + passwordMissing(s)
        if (errors.isNotEmpty()) {
            update { it.copy(errors = errors) }
            return
        }
        run(s, smtpAnyway = false)
    }

    fun connectAnyway() {
        if (job?.isActive == true) return
        val s = _state.value
        if (!s.canConnectAnyway) return
        val missing = passwordMissing(s)
        if (missing.isNotEmpty()) {
            update { it.copy(errors = missing) }
            return
        }
        run(s, smtpAnyway = true)
    }

    private fun run(s: SetupState, smtpAnyway: Boolean) {
        val form = s.form
        val draft = form.draft(id, host.nextColor()) ?: return
        val password = form.cleanPassword(s.password)
        passwordFor = SetupForm.cleanHost(form.host) to SetupForm.cleanHost(form.smtpHost)
        start(SetupPage.CHECK) { host.add(draft, password, smtpAnyway, ::onStep) }
    }

    /** Runs [block] on the model's scope, so a rotation does not stop it. */
    private fun start(page: SetupPage, block: suspend () -> SetupResult) {
        update { it.copy(page = page, busy = true, step = SetupStep.FIND_SERVER, problem = null, errors = emptySet(), notice = null) }
        job = viewModelScope.launch { finish(attempt(block)) }
    }

    private suspend fun attempt(block: suspend () -> SetupResult): SetupResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        SetupResult.NotSaved
    }

    private fun onStep(step: SetupStep) = update { if (it.busy) it.copy(step = step) else it }

    private fun finish(result: SetupResult) = update { s ->
        if (result == SetupResult.Done) {
            s.copy(
                page = SetupPage.FETCH, password = "", busy = false, step = null, problem = null, errors = emptySet(),
                mode = null, deviceNote = null, notificationsBlocked = false, finished = false,
            )
        } else {
            s.copy(busy = false, step = null, problem = SetupProblem.Failed(result), errors = marks(result))
        }
    }

    private fun marks(result: SetupResult): Set<SetupField> = result.fieldMarks()

    /** Stops the check or the sign-in; a check leads back to the fields. */
    fun cancel() {
        job?.cancel()
        job = null
        val s = _state.value
        val path = s.form.path(welcome)
        val index = path.indexOf(s.page)
        update {
            it.copy(
                busy = false, step = null, problem = null, consent = null,
                page = if (it.page == SetupPage.CHECK && index > 0) path[index - 1] else it.page,
            )
        }
    }

    val googleAvailable: Boolean get() = host.googleAvailable()

    fun googleChooser(): Intent = host.googleChooser()

    /** "Open the browser again": ends the old attempt first, so only one is left. */
    fun reopenBrowser(activity: Activity) {
        resetBrowser()
        signInWithMicrosoft(activity)
    }

    fun resetBrowser() {
        job?.cancel()
        job = null
        update { it.copy(busy = false, problem = null, consent = null) }
    }

    fun signInWithMicrosoft(activity: Activity) {
        if (job?.isActive == true) return
        val form = _state.value.form
        update { it.copy(busy = true, step = null, problem = null, errors = emptySet()) }
        job = viewModelScope.launch {
            val login = try {
                host.microsoftSignIn(activity, form.address.trim().ifEmpty { null })
            } catch (e: CancellationException) {
                throw e
            } catch (e: MicrosoftAuthException) {
                update { it.copy(busy = false, problem = SetupProblem.Microsoft(e.trouble, e.code)) }
                return@launch
            } catch (_: Exception) {
                update { it.copy(busy = false, problem = SetupProblem.Failed(SetupResult.NotSaved)) }
                return@launch
            }
            val draft = form.draft(id, host.nextColor())?.copy(address = login.user, user = login.user, loginId = login.loginId)
            if (draft == null) {
                update { it.copy(busy = false, problem = SetupProblem.Failed(SetupResult.NotSaved)) }
                return@launch
            }
            update { it.copy(page = SetupPage.CHECK, step = SetupStep.FIND_SERVER) }
            finish(attempt { host.addMicrosoft(draft, login, ::onStep) })
        }
    }

    /** The chooser returned; null when it was closed. */
    fun onGoogleAccount(email: String?) {
        if (job?.isActive == true) return
        consentRounds = 0
        googleEmail = email
        if (email == null) {
            update { it.copy(problem = SetupProblem.Google(GoogleTrouble.CANCELLED, null)) }
            return
        }
        update { it.copy(busy = true, problem = null) }
        job = viewModelScope.launch { handleGrant { host.googleAuthorize(email) } }
    }

    /** The consent screen returned. A second consent is opened, a third is reported. */
    fun onGoogleConsent(data: Intent?) {
        if (job?.isActive == true) return
        consentRounds++
        update { it.copy(busy = true, problem = null) }
        job = viewModelScope.launch { handleGrant { host.googleGrant(data) } }
    }

    fun consentLaunched() = update { it.copy(consent = null) }

    private suspend fun handleGrant(get: suspend () -> GoogleGrant) {
        val grant = try {
            get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GoogleAuthException) {
            update { it.copy(busy = false, problem = SetupProblem.Google(e.trouble, e.code)) }
            return
        }
        when (grant) {
            is GoogleGrant.Consent -> update {
                if (consentRounds >= 2) {
                    it.copy(busy = false, consent = null, problem = SetupProblem.GoogleAskedAgain)
                } else {
                    it.copy(busy = false, consent = grant.intent)
                }
            }
            is GoogleGrant.Token -> {
                val email = googleEmail
                val draft = _state.value.form.draft(id, host.nextColor())?.copy(address = email.orEmpty(), user = email.orEmpty())
                if (draft == null || email == null) {
                    update { it.copy(busy = false, problem = SetupProblem.Failed(SetupResult.NotSaved)) }
                    return
                }
                update { it.copy(page = SetupPage.CHECK, step = SetupStep.FIND_SERVER) }
                finish(attempt { host.addGoogle(draft, grant.value, ::onStep) })
            }
        }
    }

    // --- the fetch page and the device pages ---

    /** How often to fetch; saved at once, the setup goes on with it. */
    fun setMode(mode: SyncMode) {
        update { it.copy(mode = mode) }
        host.setMode(id, mode)
    }

    /** To the next page the device needs, or the end of the setup. */
    fun skip() = advance()

    private fun advance() {
        if (advancing?.isActive == true) return
        advancing = viewModelScope.launch { advanceNow() }
    }

    private suspend fun chosenMode(): SyncMode =
        _state.value.mode ?: host.accounts.first().find { it.id == id }?.mode ?: suggestedMode(_state.value.form.kind)

    private suspend fun advanceNow() {
        val page = _state.value.page
        val next = nextDevicePage(page, host.device.first(), chosenMode())
        waiting = false
        update { s ->
            s.copy(
                page = next ?: s.page, finished = next == null, deviceNote = null, notificationsBlocked = false,
            )
        }
    }

    /** [opened]: a settings page was opened. If not, the way is shown in words. */
    fun settingsOpened(opened: Boolean) {
        waiting = opened
        update { it.copy(deviceNote = if (opened) null else DeviceNote.SETTINGS_MISSING) }
    }

    /** The user is back in the app. Goes on only if the settings were opened and gave what the page asked for. */
    fun resumed() {
        if (!waiting) return
        waiting = false
        viewModelScope.launch {
            host.refreshDevice()
            val device = host.device.first()
            val given = when (_state.value.page) {
                SetupPage.NOTIFICATIONS -> device.notificationsAllowed
                SetupPage.BATTERY -> device.unrestricted
                else -> false
            }
            if (given) advanceNow()
        }
    }

    /** The system dialog for notifications was answered; [mayAskAgain]: Android would show it once more. */
    fun notificationAnswer(granted: Boolean, mayAskAgain: Boolean) {
        host.refreshDevice()
        if (granted) {
            advance()
        } else if (!mayAskAgain) {
            update { it.copy(notificationsBlocked = true, deviceNote = null) }
        }
    }

    /** "Done" on the Samsung page. */
    fun samsungDone() {
        host.samsungStepDone()
        advance()
    }

    fun askForImap(activity: Activity) {
        viewModelScope.launch {
            val given = try {
                host.askForImap(id, activity)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            update { it.copy(deviceNote = if (given) null else DeviceNote.IMAP_FAILED) }
        }
    }
}
