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
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why a signature file or pasted text was not taken. */
enum class SignatureProblem { EMPTY, TOO_LARGE, UNREADABLE }

enum class AccountsPage { LIST, ACCOUNT, FETCH, POP3_RULE, SIGN_AGAIN, SERVERS, SIGNATURE }

/** The page of an account that the screen opens at. */
enum class AccountEntry(internal val page: AccountsPage) {
    SIGN_IN(AccountsPage.SIGN_AGAIN),
    SIGNATURE(AccountsPage.SIGNATURE),
    ACCOUNT(AccountsPage.ACCOUNT),
    FETCH(AccountsPage.FETCH),
}

/** The question before an account is removed. */
data class RemoveAsk(val id: String, val title: String, val kind: AccountKind, val waiting: Int, val unsent: Int = 0) {
    override fun toString() = "RemoveAsk(redacted)"

    companion object {
        /** The count of unsent mails could not be read: the question says that some may go too. */
        const val UNKNOWN = -1
    }
}

data class AccountsState(
    val page: AccountsPage = AccountsPage.LIST,
    val id: String? = null,
    /** What is typed in the name field; empty means the address. */
    val name: String = "",
    /** The rule being edited, not saved yet. */
    val rule: Pop3Rule = Pop3Rule(),
    val daysText: String = rule.days.toString(),
    val removeAsk: RemoveAsk? = null,
    /** The last account is gone: the route goes to the welcome page. */
    val noAccounts: Boolean = false,
    /** The account this screen was opened for is not there (any more): the screen closes. */
    val gone: Boolean = false,
    /** Typed on the sign-in-again and servers pages. Only in memory; never saved. */
    val password: String = "",
    val busy: Boolean = false,
    val problem: SetupProblem? = null,
    /** Fields to mark. */
    val errors: Set<SetupField> = emptySet(),
    /** Google wants this opened; call [AccountsViewModel.consentLaunched] afterwards. */
    val consent: PendingIntent? = null,
    val servers: ServersForm? = null,
    /** The mailbox changes and this many actions are still waiting: asked before anything is checked. */
    val moveWaiting: Int? = null,
    /** Name, signature and switches of the open account; null until they are read. */
    val sender: SenderDraft? = null,
    /** The HTML signature of the open account; null: none, the text field is shown. */
    val signatureHtml: String? = null,
    /** Pictures that lay next to the file just loaded and are therefore not in the signature. */
    val missingImages: Int = 0,
    /** Why the last file or pasted text was not taken; null: nothing wrong. */
    val signatureProblem: SignatureProblem? = null,
    /** Other accounts that have an HTML signature to take over. */
    val signatureSources: List<AccountUi> = emptyList(),
) {
    /** Only a failing outgoing server can be skipped. */
    val canSaveAnyway: Boolean
        get() = when (val r = (problem as? SetupProblem.Failed)?.result) {
            is SetupResult.Refused -> r.part == ServerPart.OUTGOING
            is SetupResult.Trouble -> r.part == ServerPart.OUTGOING
            else -> false
        }

    override fun toString() = "AccountsState(redacted)"
}

/** What is typed on the servers page, without the password. */
data class ServersForm(
    val user: String,
    val host: String,
    val port: String,
    val security: MailSecurity,
    val smtpHost: String,
    val smtpPort: String,
    val smtpSecurity: MailSecurity,
) {
    override fun toString() = "ServersForm(redacted)"

    companion object {
        fun of(account: AccountUi) = ServersForm(
            user = account.user,
            host = account.incoming.host,
            port = account.incoming.port.toString(),
            security = account.incoming.security,
            smtpHost = account.smtp?.host.orEmpty(),
            smtpPort = (account.smtp?.port ?: 465).toString(),
            smtpSecurity = account.smtp?.security ?: MailSecurity.TLS,
        )
    }
}

private fun String.sameAs(other: String?) = trim().equals(other, ignoreCase = true)

/** A host or the user changed: the password must be typed again. */
internal fun ServersForm.needsPassword(account: AccountUi): Boolean =
    changesMailbox(account) || (smtpHost.isNotBlank() && !smtpHost.sameAs(account.smtp?.host))

/** Another mailbox: the mails of the account are loaded again (POP3: they stay). */
internal fun ServersForm.changesMailbox(account: AccountUi): Boolean =
    (account.kind != AccountKind.GMAIL && !host.sameAs(account.incoming.host)) || !user.sameAs(account.user)

private const val PAGE = "page"
private const val ID = "id"
private const val AT_START = "atStart"
const val NAME_MAX = 60

class AccountsViewModel(
    private val host: AccountsHost,
    private val saved: SavedStateHandle,
    /** The account this screen is for: it opens at [entry] and has no list, "back" on that page leaves. Null: the list. */
    private val only: String? = null,
    private val entry: AccountEntry = AccountEntry.SIGN_IN,
) : ViewModel() {
    private val list = MutableStateFlow<List<AccountUi>?>(null)

    /** Null until the list is read. */
    val accounts: StateFlow<List<AccountUi>?> = list.asStateFlow()

    private val _state = MutableStateFlow(AccountsState())
    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private val _current = MutableStateFlow<AccountUi?>(null)
    private var job: Job? = null
    private var consentRounds = 0
    private var googleEmail: String? = null

    /** The open account as the list shows it; null on the list. */
    val current: StateFlow<AccountUi?> = _current.asStateFlow()

    init {
        val page = saved.get<String>(PAGE)?.let { runCatching { AccountsPage.valueOf(it) }.getOrNull() }
        val id = saved.get<String>(ID)
        if (page != null && id != null) {
            _state.value = AccountsState(page = page, id = id)
        } else if (only != null) {
            set(AccountsState(entry.page, only))
            saved[AT_START] = true
        }
        // The page would come in empty and be composed on its way otherwise.
        host.accountsNow()?.let(::onAccounts)
        viewModelScope.launch { host.accounts.collect(::onAccounts) }
    }

    private fun onAccounts(accounts: List<AccountUi>) {
        list.value = accounts
        val now = _state.value
        val open = now.id?.let { id -> accounts.find { it.id == id } }
        _current.value = open
        if (now.id != null && open == null) {
            // The open account is gone: back to the list, if there is one.
            leaveAccount(now.noAccounts)
        } else if (open != null && now.name.isEmpty() && now.page == AccountsPage.ACCOUNT) {
            _state.update { it.copy(name = nameOf(open)) }
        } else if (open != null && now.page == AccountsPage.SIGNATURE && now.sender == null) {
            // Restored after the process was gone: the texts are read again.
            loadSender(open.id)
        } else if (open != null && now.page == AccountsPage.SERVERS && now.servers == null) {
            // Restored after the process was gone: the fields are read again, the password is not there.
            _state.update { it.copy(servers = ServersForm.of(open)) }
        }
    }

    private fun nameOf(account: AccountUi) = if (account.title == account.address) "" else account.title

    private fun set(state: AccountsState) {
        // Any later move is no longer "straight in".
        if (state.page != entry.page) saved[AT_START] = false
        _state.value = state
        saved[PAGE] = state.page.name
        saved[ID] = state.id
    }

    private fun leaveAccount(noAccounts: Boolean) = set(AccountsState(noAccounts = noAccounts, gone = only != null && !noAccounts))

    /** Whether "back" leaves the screen from [page]. */
    fun leavesFrom(page: AccountsPage): Boolean =
        page == AccountsPage.LIST ||
            only != null && (page == AccountsPage.ACCOUNT || page == entry.page && saved.get<Boolean>(AT_START) == true)

    /** Back to the page "back" leaves from. */
    fun toStart() {
        while (back()) Unit
    }

    /** The name field of the account page always shows the saved name. */
    private fun AccountsState.withName() = copy(name = current.value?.let(::nameOf) ?: name)

    private fun toAccount() = change { it.cleared(AccountsPage.ACCOUNT).withName() }

    private fun change(update: (AccountsState) -> AccountsState) = set(update(_state.value))

    fun open(id: String) {
        val account = list.value?.find { it.id == id }
        set(AccountsState(AccountsPage.ACCOUNT, id, name = account?.let(::nameOf).orEmpty()))
        _current.value = account
    }

    fun openFetch() = change { it.copy(page = AccountsPage.FETCH) }

    fun openRule() {
        val rule = current.value?.pop3Rule ?: return
        change { it.copy(page = AccountsPage.POP3_RULE, rule = rule, daysText = rule.days.toString()) }
    }

    fun openSignature() {
        val id = current.value?.id ?: return
        change { it.copy(page = AccountsPage.SIGNATURE, sender = null, signatureHtml = null, missingImages = 0, signatureProblem = null) }
        loadSender(id)
    }

    private fun loadSender(id: String) {
        viewModelScope.launch {
            val read = try {
                host.sender(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SenderDraft()
            }
            val html = try {
                host.signatureHtml(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val sources = list.value.orEmpty().filter { other ->
                other.id != id && try {
                    host.signatureHtml(other.id) != null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            _state.update {
                if (it.page == AccountsPage.SIGNATURE && it.id == id && it.sender == null) {
                    it.copy(sender = read, signatureHtml = html, signatureSources = sources)
                } else it
            }
        }
    }

    /** The bytes of a signature file or pasted text: cleaned and kept as the HTML signature of the open account. */
    fun importSignature(bytes: ByteArray?) {
        val id = _state.value.id ?: return
        if (bytes == null) {
            _state.update { it.copy(signatureProblem = SignatureProblem.UNREADABLE) }
            return
        }
        when (val result = com.prudii.mail.rules.importSignature(bytes)) {
            is com.prudii.mail.rules.SignatureResult.Ok -> {
                val html = result.import.html
                _state.update { it.copy(signatureHtml = html, missingImages = result.import.missingImages, signatureProblem = null) }
                editSender { it.copy(signature = "") }
                viewModelScope.launch { saveHtml(id, html) }
            }
            com.prudii.mail.rules.SignatureResult.Empty -> _state.update { it.copy(signatureProblem = SignatureProblem.EMPTY) }
            com.prudii.mail.rules.SignatureResult.TooLarge -> _state.update { it.copy(signatureProblem = SignatureProblem.TOO_LARGE) }
        }
    }

    /** Takes the HTML signature of another account. */
    fun takeSignatureFrom(otherId: String) {
        val id = _state.value.id ?: return
        viewModelScope.launch {
            val html = try {
                host.signatureHtml(otherId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@launch
            _state.update { it.copy(signatureHtml = html, missingImages = 0, signatureProblem = null) }
            editSender { it.copy(signature = "") }
            saveHtml(id, html)
        }
    }

    /** Removes the HTML signature: the text field is back. */
    fun removeSignatureHtml() {
        val id = _state.value.id ?: return
        _state.update { it.copy(signatureHtml = null, missingImages = 0, signatureProblem = null) }
        viewModelScope.launch { saveHtml(id, null) }
    }

    fun signatureProblemSeen() = _state.update { it.copy(signatureProblem = null) }

    private suspend fun saveHtml(id: String, html: String?) {
        try {
            host.setSignatureHtml(id, html)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update { it.copy(signatureProblem = SignatureProblem.UNREADABLE) }
        }
    }

    private fun editSender(change: (SenderDraft) -> SenderDraft) {
        val id = _state.value.id ?: return
        val now = _state.value.sender ?: return
        val next = change(now)
        if (next == now) return
        _state.update { it.copy(sender = next) }
        host.setSender(id, next)
    }

    fun setSenderName(text: String) =
        editSender { it.copy(name = text.filterNot { c -> c == '\n' || c == '\r' }.take(SENDER_NAME_LIMIT)) }

    fun setSignature(text: String) = editSender { it.copy(signature = text.take(SIGNATURE_LIMIT)) }

    fun setSignatureOnNew(on: Boolean) = editSender { it.copy(onNew = on) }

    fun setSignatureOnReply(on: Boolean) = editSender { it.copy(onReply = on) }

    /** One step back; false: nothing is left to go back to, the screen closes. */
    fun back(): Boolean {
        val page = _state.value.page
        val secret = page == AccountsPage.SIGN_AGAIN || page == AccountsPage.SERVERS
        if (secret) {
            job?.cancel()
            job = null
        }
        // Came straight to this page: the way back is where the user was.
        if (leavesFrom(page)) {
            // The screen closes, but the page may stay in memory: nothing typed stays with it.
            if (secret) _state.update { it.copy(password = "", busy = false, consent = null) }
            return false
        }
        when {
            page == AccountsPage.ACCOUNT -> set(AccountsState())
            secret -> toAccount()
            else -> change { it.copy(page = AccountsPage.ACCOUNT).withName() }
        }
        return true
    }

    /** Another page takes the place of this screen: a sign-in that runs stops, and the password that was typed goes. */
    fun leave() {
        val page = _state.value.page
        if (page != AccountsPage.SIGN_AGAIN && page != AccountsPage.SERVERS) return
        job?.cancel()
        job = null
        _state.update { it.copy(password = "", busy = false, consent = null) }
    }

    fun setName(text: String) {
        val id = _state.value.id ?: return
        val clean = text.filterNot { it == '\n' || it == '\r' }.take(NAME_MAX)
        val color = current.value?.color ?: return
        _state.update { it.copy(name = clean) }
        host.setLook(id, clean.trim(), color)
    }

    fun setColor(color: Int) {
        val id = _state.value.id ?: return
        host.setLook(id, _state.value.name.trim(), color)
    }

    /** "Automatic": the account gets the colour that is free, as a new account would. */
    fun setColorAuto() = setColor(host.nextColor())

    fun setMode(mode: SyncMode) {
        val id = _state.value.id ?: return
        host.setMode(id, mode)
    }

    fun setWifiOnly(on: Boolean) {
        val id = _state.value.id ?: return
        host.setWifiOnly(id, on)
    }

    fun setNotify(on: Boolean) {
        val id = _state.value.id ?: return
        host.setNotify(id, on)
    }

    /** Android may have changed what the account can announce. */
    fun refreshDevice() = host.refreshDevice()

    fun fetchNow() {
        val id = _state.value.id ?: return
        host.fetch(id)
    }

    fun setRule(rule: Pop3Rule) = change { it.copy(rule = rule, daysText = rule.days.toString()) }

    /** Only a number of days from 1 to 365 changes the rule. */
    fun setDays(text: String) {
        val days = text.trim().toIntOrNull()?.takeIf { it in 1..365 }
        change { it.copy(daysText = text, rule = if (days != null) it.rule.copy(days = days) else it.rule) }
    }

    private fun daysValid(): Boolean {
        val now = _state.value
        return now.rule.keep != Pop3Keep.AFTER_DAYS || now.daysText.trim().toIntOrNull()?.let { it in 1..365 } == true
    }

    /** The rule also hits mails that are already fetched. Shown before saving. */
    fun ruleSharper(): Boolean = current.value?.pop3Rule?.let { _state.value.rule.soonerThan(it) } == true

    fun saveRule() {
        val id = _state.value.id ?: return
        if (!daysValid()) return
        host.setPop3Rule(id, _state.value.rule)
        change { it.copy(page = AccountsPage.ACCOUNT) }
    }

    fun askRemove() {
        val account = current.value ?: return
        viewModelScope.launch {
            val waiting = host.waitingActions(account.id)
            val unsent = try {
                host.unsentMails(account.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RemoveAsk.UNKNOWN
            }
            _state.update { it.copy(removeAsk = RemoveAsk(account.id, account.title, account.kind, waiting, unsent)) }
        }
    }

    fun cancelRemove() = _state.update { it.copy(removeAsk = null) }

    fun confirmRemove() {
        val ask = _state.value.removeAsk ?: return
        val last = list.value.orEmpty().none { it.id != ask.id }
        host.remove(ask.id)
        leaveAccount(last)
        _current.value = null
    }

    // --- sign in again and servers ---

    private fun AccountsState.cleared(page: AccountsPage, servers: ServersForm? = null) = copy(
        page = page, password = "", busy = false, problem = null, errors = emptySet(), consent = null,
        servers = servers, moveWaiting = null,
    )

    fun openSignAgain() {
        if (current.value == null) return
        job?.cancel()
        job = null
        change { it.cleared(AccountsPage.SIGN_AGAIN) }
    }

    fun openServers() {
        val account = current.value ?: return
        job?.cancel()
        job = null
        change { it.cleared(AccountsPage.SERVERS, ServersForm.of(account)) }
    }

    fun setPassword(text: String) =
        _state.update { it.copy(password = text, problem = null, errors = it.errors - SetupField.PASSWORD, moveWaiting = null) }

    val googleAvailable: Boolean get() = host.googleAvailable()

    /** One attempt with the typed password, at the account's own server. */
    fun signAgain() {
        val account = current.value ?: return
        if (job?.isActive == true) return
        val password = _state.value.password
        if (password.isBlank()) {
            _state.update { it.copy(errors = setOf(SetupField.PASSWORD), problem = null) }
            return
        }
        val clean = SetupForm(presetId = account.presetId).cleanPassword(password)
        run { host.signInAgain(account.id, clean) }
    }

    fun signAgainWithGoogle() {
        val account = current.value ?: return
        if (job?.isActive == true) return
        consentRounds = 0
        googleEmail = account.user
        _state.update { it.copy(busy = true, problem = null, errors = emptySet()) }
        job = viewModelScope.launch { handleGrant(account.id) { host.googleAuthorize(account.user) } }
    }

    /** The consent screen returned. A second consent is opened, a third is reported. */
    fun onGoogleConsent(data: Intent?) {
        val account = current.value ?: return
        if (job?.isActive == true) return
        consentRounds++
        _state.update { it.copy(busy = true, problem = null) }
        job = viewModelScope.launch { handleGrant(account.id) { host.googleGrant(data) } }
    }

    fun consentLaunched() = _state.update { it.copy(consent = null) }

    private suspend fun handleGrant(id: String, get: suspend () -> GoogleGrant) {
        val grant = try {
            get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GoogleAuthException) {
            _state.update { it.copy(busy = false, problem = SetupProblem.Google(e.trouble, e.code)) }
            return
        } catch (_: Exception) {
            _state.update { it.copy(busy = false, problem = SetupProblem.Failed(SetupResult.NotSaved)) }
            return
        }
        when (grant) {
            is GoogleGrant.Consent -> _state.update {
                if (consentRounds >= 2) {
                    it.copy(busy = false, consent = null, problem = SetupProblem.GoogleAskedAgain)
                } else {
                    it.copy(busy = false, consent = grant.intent)
                }
            }
            is GoogleGrant.Token -> {
                val email = googleEmail.orEmpty()
                finishAgain(attempt { host.googleAgain(id, email, grant.value) })
            }
        }
    }

    fun signAgainWithMicrosoft(activity: Activity) {
        val account = current.value ?: return
        if (job?.isActive == true) return
        _state.update { it.copy(busy = true, problem = null, errors = emptySet()) }
        job = viewModelScope.launch {
            val login = try {
                host.microsoftSignIn(activity, account.user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MicrosoftAuthException) {
                _state.update { it.copy(busy = false, problem = SetupProblem.Microsoft(e.trouble, e.code)) }
                return@launch
            } catch (_: Exception) {
                _state.update { it.copy(busy = false, problem = SetupProblem.Failed(SetupResult.NotSaved)) }
                return@launch
            }
            finishAgain(attempt { host.microsoftAgain(account.id, login) })
        }
    }

    /** Stops a running sign-in or check. */
    fun cancelRun() {
        job?.cancel()
        job = null
        _state.update { it.copy(busy = false, consent = null, moveWaiting = null) }
    }

    private fun run(block: suspend () -> SetupResult) {
        _state.update { it.copy(busy = true, problem = null, errors = emptySet(), moveWaiting = null) }
        job = viewModelScope.launch { finishAgain(attempt(block)) }
    }

    private suspend fun attempt(block: suspend () -> SetupResult): SetupResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        SetupResult.NotSaved
    }

    private fun finishAgain(result: SetupResult) {
        if (result == SetupResult.Done) {
            toAccount()
        } else {
            _state.update {
                it.copy(busy = false, problem = SetupProblem.Failed(result), errors = result.fieldMarks(), moveWaiting = null)
            }
        }
    }

    private fun editServers(vararg fields: SetupField, change: (ServersForm) -> ServersForm) = _state.update {
        val form = it.servers ?: return@update it
        it.copy(servers = change(form), problem = null, errors = it.errors - fields.toSet(), moveWaiting = null)
    }

    fun setUser(text: String) = editServers(SetupField.USER) { it.copy(user = text) }

    fun setHost(text: String) = editServers(SetupField.HOST) { it.copy(host = text) }

    fun setPort(text: String) = editServers(SetupField.PORT) { it.copy(port = text.filter(Char::isDigit).take(5)) }

    fun setSecurity(security: MailSecurity) = editServers(SetupField.PORT) { it.copy(security = security) }

    fun setSmtpHost(text: String) = editServers(SetupField.SMTP_HOST) { it.copy(smtpHost = text) }

    fun setSmtpPort(text: String) = editServers(SetupField.SMTP_PORT) { it.copy(smtpPort = text.filter(Char::isDigit).take(5)) }

    fun setSmtpSecurity(security: MailSecurity) = editServers(SetupField.SMTP_PORT) { it.copy(smtpSecurity = security) }

    /** Check, then save. [anyway]: a failing outgoing server does not stop it. */
    fun saveServers(anyway: Boolean = false) = submitServers(anyway, confirmed = false)

    /** The user agreed to the new mailbox, whose actions that wait are lost. */
    fun confirmMove() = submitServers(anyway = false, confirmed = true)

    fun cancelMove() = _state.update { it.copy(moveWaiting = null) }

    private fun submitServers(anyway: Boolean, confirmed: Boolean) {
        val account = current.value ?: return
        val now = _state.value
        val form = now.servers ?: return
        if (job?.isActive == true) return
        val gmail = account.kind == AccountKind.GMAIL
        val inHost = if (gmail) account.incoming.host else SetupForm.cleanHost(form.host)
        val port = if (gmail) account.incoming.port else SetupForm.cleanPort(form.port)
        val smtpGiven = form.smtpHost.isNotBlank()
        val smtpHost = if (smtpGiven) SetupForm.cleanHost(form.smtpHost) else null
        val smtpPort = if (smtpGiven) SetupForm.cleanPort(form.smtpPort) else null
        val errors = buildSet {
            if (form.user.isBlank()) add(SetupField.USER)
            if (inHost == null) add(SetupField.HOST)
            if (port == null) add(SetupField.PORT)
            if (smtpGiven && smtpHost == null) add(SetupField.SMTP_HOST)
            if (smtpGiven && smtpPort == null) add(SetupField.SMTP_PORT)
            // An outgoing server that is there cannot be taken away; one that is missing can stay missing.
            if (!smtpGiven && account.smtp != null) add(SetupField.SMTP_HOST)
        }
        if (errors.isNotEmpty()) {
            _state.update { it.copy(errors = errors, problem = null) }
            return
        }
        val password = SetupForm(presetId = account.presetId).cleanPassword(now.password)
        if (password.isEmpty() && form.needsPassword(account)) {
            // No connection: the saved password goes only to the servers it was entered for.
            _state.update {
                it.copy(problem = SetupProblem.Failed(SetupResult.PasswordNeeded), errors = setOf(SetupField.PASSWORD))
            }
            return
        }
        val incoming = ServerDraft(inHost!!, port!!, if (gmail) account.incoming.security else form.security)
        val smtp = if (smtpGiven) ServerDraft(smtpHost!!, smtpPort!!, form.smtpSecurity) else null
        _state.update { it.copy(busy = true, problem = null, errors = emptySet(), moveWaiting = null) }
        job = viewModelScope.launch {
            if (!confirmed && account.kind != AccountKind.POP3 && form.changesMailbox(account)) {
                val waiting = waitingOf(account.id)
                if (waiting > 0) {
                    _state.update { it.copy(busy = false, moveWaiting = waiting) }
                    return@launch
                }
            }
            finishAgain(attempt { host.changeServers(account.id, form.user.trim(), incoming, smtp, password, anyway) })
        }
    }

    private suspend fun waitingOf(id: String): Int = try {
        host.waitingActions(id)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }

    fun welcomeShown() = _state.update { it.copy(noAccounts = false) }
}
