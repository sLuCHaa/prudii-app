package com.prudii.mail.accounts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AccountsPage { LIST, ACCOUNT, FETCH, POP3_RULE }

/** The question before an account is removed. */
data class RemoveAsk(val id: String, val title: String, val kind: AccountKind, val waiting: Int) {
    override fun toString() = "RemoveAsk(redacted)"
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
) {
    override fun toString() = "AccountsState(redacted)"
}

private const val PAGE = "page"
private const val ID = "id"
const val NAME_MAX = 60

class AccountsViewModel(
    private val host: AccountsHost,
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val list = MutableStateFlow<List<AccountUi>?>(null)

    /** Null until the list is read. */
    val accounts: StateFlow<List<AccountUi>?> = list.asStateFlow()

    private val _device = MutableStateFlow<DeviceUi?>(null)
    val device: StateFlow<DeviceUi?> = _device.asStateFlow()

    private val _state = MutableStateFlow(AccountsState())
    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private val _current = MutableStateFlow<AccountUi?>(null)

    /** The open account as the list shows it; null on the list. */
    val current: StateFlow<AccountUi?> = _current.asStateFlow()

    init {
        val page = saved.get<String>(PAGE)?.let { runCatching { AccountsPage.valueOf(it) }.getOrNull() }
        val id = saved.get<String>(ID)
        if (page != null && id != null) _state.value = AccountsState(page = page, id = id)
        viewModelScope.launch { host.accounts.collect(::onAccounts) }
        viewModelScope.launch { host.device.collect { _device.value = it } }
    }

    private fun onAccounts(accounts: List<AccountUi>) {
        list.value = accounts
        val now = _state.value
        val open = now.id?.let { id -> accounts.find { it.id == id } }
        _current.value = open
        if (now.id != null && open == null) {
            // The open account is gone: back to the list.
            set(AccountsState(noAccounts = now.noAccounts))
        } else if (open != null && now.name.isEmpty() && now.page == AccountsPage.ACCOUNT) {
            _state.update { it.copy(name = nameOf(open)) }
        }
    }

    private fun nameOf(account: AccountUi) = if (account.title == account.address) "" else account.title

    private fun set(state: AccountsState) {
        _state.value = state
        saved[PAGE] = state.page.name
        saved[ID] = state.id
    }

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

    /** One step back; false: nothing is left to go back to, the screen closes. */
    fun back(): Boolean {
        when (_state.value.page) {
            AccountsPage.LIST -> return false
            AccountsPage.ACCOUNT -> set(AccountsState())
            AccountsPage.FETCH, AccountsPage.POP3_RULE -> change { it.copy(page = AccountsPage.ACCOUNT) }
        }
        return true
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

    fun setMode(mode: SyncMode) {
        val id = _state.value.id ?: return
        host.setMode(id, mode)
    }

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
            _state.update { it.copy(removeAsk = RemoveAsk(account.id, account.title, account.kind, waiting)) }
        }
    }

    fun cancelRemove() = _state.update { it.copy(removeAsk = null) }

    fun confirmRemove() {
        val ask = _state.value.removeAsk ?: return
        val last = list.value.orEmpty().none { it.id != ask.id }
        host.remove(ask.id)
        set(AccountsState(noAccounts = last))
        _current.value = null
    }

    fun setKeepAlive(on: Boolean) = host.setKeepAlive(on)

    fun samsungDone() = host.samsungStepDone()

    /** After the user came back from a settings page. */
    fun refreshDevice() = host.refreshDevice()

    fun welcomeShown() = _state.update { it.copy(noAccounts = false) }
}
