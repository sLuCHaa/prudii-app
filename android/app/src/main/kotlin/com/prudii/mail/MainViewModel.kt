package com.prudii.mail

import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.settings.SettingsPages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val SESSION = "setupSession"
private const val ACCOUNTS_SESSION = "accountsSession"
private const val FROM_BUTTON = "composeFromButton"

/** Where the mail list, the notification and the band send the user on the account screen. */
internal interface AccountTargets {
    fun openAccounts()

    /** Opens "Sign in again" of this account. */
    fun signInAgain(accountId: String)

    /** Opens the area "This device". */
    fun fixPause()

    /** The pages of the outbox and of the drafts on this device. */
    fun openOutbox()
    fun openDrafts()

    /** The list of the settings pages. */
    fun openSettings()

    /** The page "Updates" of the settings. */
    fun openUpdates()
}

/** The bar at the bottom after sending. [at] is when it appeared. Nothing here holds an address or a subject. */
internal sealed class SendNotice(val at: Long) {
    /** "Sending …" with "Undo" for the draft [draftId]. */
    class Sending(val draftId: Long, at: Long, val millis: Long = com.prudii.mail.sync.UNDO_MILLIS) : SendNotice(at)
    class TooLate(at: Long) : SendNotice(at)
    class Offline(at: Long) : SendNotice(at)
}

/** Which screen is shown. The setup is the first one when there is no account yet. */
internal class MainViewModel(private val saved: SavedStateHandle, startWithSetup: Boolean = false) :
    ViewModel(), AccountTargets {
    val navigation = MailNavigation(saved).also { if (startWithSetup && saved.get<Any>("screenStack") == null) it.reset(Screen.Setup) }

    private val accounts = MutableStateFlow(false)
    private val setup = MutableStateFlow(false)
    private val signAgain = MutableStateFlow<String?>(null)
    private val top = MutableStateFlow<Screen>(Screen.Inbox)

    // Every notice waits its turn: the newest is shown, the one before comes back when it goes, so no "Undo" is lost.
    private val pendingNotices = MutableStateFlow<List<SendNotice>>(emptyList())
    private val sendNotice = MutableStateFlow<SendNotice?>(null)
    val sendNotices: StateFlow<SendNotice?> = sendNotice.asStateFlow()

    fun showSendNotice(notice: SendNotice) {
        pendingNotices.value = pendingNotices.value + notice
        sendNotice.value = notice
    }

    /** Takes [notice] away. True only for the call that really removed it. */
    fun hideSendNotice(notice: SendNotice): Boolean {
        var removed = false
        pendingNotices.update { list -> if (list.any { it === notice }) { removed = true; list.filterNot { it === notice } } else list }
        sendNotice.value = pendingNotices.value.lastOrNull()
        return removed
    }

    /** Undo runs in the model, so a turn of the screen cannot leave a restored draft unopened. A second tap does nothing. */
    fun undoSend(notice: SendNotice.Sending, undo: suspend (Long) -> Undone) {
        if (!hideSendNotice(notice)) return
        viewModelScope.launch {
            val done = try {
                undo(notice.draftId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Undone.TOO_LATE
            }
            when (done) {
                Undone.BACK -> {
                    // The old writing model is locked (it sent): the reopened draft gets a model of its own.
                    saved["composeSession"] = composeSession + 1
                    saved[FROM_BUTTON] = null
                    navigation.push(Screen.Compose(notice.draftId))
                    update()
                }
                Undone.TOO_LATE -> showSendNotice(SendNotice.TooLate(System.currentTimeMillis()))
            }
        }
    }

    /** Counts the writing screens: a screen of the same draft that opens again (after "Undo") gets a new state. */
    val composeSession: Int get() = saved["composeSession"] ?: 0

    /** The draft that the "compose" button opened: its screen grows out of the button. */
    val composeFromButton: Long? get() = saved[FROM_BUTTON]

    /** The key of the state holder of the writing screen of [draftId]. */
    fun composeKey(draftId: Long) = "compose$draftId-$composeSession"

    val accountsOpen: StateFlow<Boolean> = accounts.asStateFlow()
    val setupOpen: StateFlow<Boolean> = setup.asStateFlow()

    /** The screen on top of the stack. */
    val shown: StateFlow<Screen> = top.asStateFlow()

    /** Every new setup gets its own state, the old one is dropped. */
    val setupSession: Int get() = saved[SESSION] ?: 0

    /** The account the account screen opens at "Sign in again"; null: the list. */
    val signAgainOf: StateFlow<String?> = signAgain.asStateFlow()

    /** Every way in gets its own account screen state, so that an old page does not come back. */
    val accountsSession: Int get() = saved[ACCOUNTS_SESSION] ?: 0

    /** The key of the state holder of [screen]. Screens below each other keep their own. */
    fun accountsKey(screen: Screen.Accounts) = "accounts${saved[sessionOf(screen)] ?: accountsSession}"

    private fun sessionOf(screen: Screen.Accounts) = ACCOUNTS_SESSION + ":" + navigation.encode(screen)

    private fun newSession(screen: Screen.Accounts) {
        saved[ACCOUNTS_SESSION] = accountsSession + 1
        saved[sessionOf(screen)] = accountsSession
    }

    init {
        update()
    }

    private fun update() {
        val screen = navigation.top
        top.value = screen
        accounts.value = screen is Screen.Accounts
        setup.value = screen is Screen.Setup
        signAgain.value = (screen as? Screen.Accounts)?.takeIf { it.entry == AccountEntry.SIGN_IN }?.id
    }

    /** "Accounts and fetching": the overview of the settings, where the accounts stand. */
    override fun openAccounts() = openSettings(null)

    override fun signInAgain(accountId: String) = showAccounts(accountId)

    // The page "Notifications and fetching" has the area "This device".
    override fun fixPause() = openSettings(SettingsPages.NOTIFICATIONS)

    private fun showAccounts(signAgain: String) {
        val screen = Screen.Accounts(signAgain)
        newSession(screen)
        // One "Sign in again" takes the place of another; an account the user has open stays below.
        navigation.popWhile { it is Screen.Accounts && it.entry == AccountEntry.SIGN_IN || it is Screen.Setup }
        navigation.push(screen)
        update()
    }

    /** The signature page of an account, from the settings; back leads to the settings. */
    fun openAccountSignature(accountId: String) {
        val screen = Screen.Accounts(accountId, AccountEntry.SIGNATURE)
        newSession(screen)
        navigation.push(screen)
        update()
    }

    /** The fetch choice of an account, from the settings; back leads to the settings. */
    fun openAccountFetch(accountId: String) {
        val screen = Screen.Accounts(accountId, AccountEntry.FETCH)
        newSession(screen)
        navigation.push(screen)
        update()
    }

    /** [screen] was chosen in the overview: it takes the place of what is open above that. False: it is shown already. */
    fun openFromHome(screen: Screen): Boolean {
        if (navigation.top == screen) return false
        if (screen is Screen.Accounts) newSession(screen)
        navigation.change { chosenFromHome(it, screen) }
        update()
        return true
    }

    /** One page back beside the overview; from the first one to what lies below the settings. */
    fun backBesideHome() {
        navigation.change { stack -> runStart(stack)?.let { stack.take(it) + backInRun(stack.drop(it)) } ?: stack }
        update()
    }

    /** Leaves the settings with all their pages. */
    fun closeSettings() {
        navigation.change { stack -> runStart(stack)?.let(stack::take) ?: stack }
        update()
    }

    /** The account of [screen] is not there any more. */
    fun accountGone(screen: Screen.Accounts) {
        navigation.remove(screen)
        update()
    }

    fun closeAccounts() {
        if (navigation.top is Screen.Accounts) navigation.pop()
        update()
    }

    fun openSetup() {
        saved[SESSION] = setupSession + 1
        navigation.push(Screen.Setup)
        update()
    }

    fun closeSetup() {
        if (navigation.top is Screen.Setup && !navigation.pop()) navigation.reset(Screen.Inbox)
        update()
    }

    /** Opens a page of the settings above what is shown; back leads there. The overview is there once: it comes back. */
    fun openSettings(page: String?) {
        val screen = Screen.Settings(page)
        val run = runStart(navigation.stack.value)
        val at = navigation.stack.value.indexOfLast { it.isOverview }
        if (screen.isOverview && run != null && at >= run) navigation.change { it.take(at + 1) } else navigation.push(screen)
        update()
    }

    /** A mail was asked for from outside: the list with it opens above whatever is shown, back leads there. */
    fun showInbox() {
        navigation.push(Screen.Inbox)
        update()
    }

    /** The outbox page above what is shown; back leads there. */
    override fun openOutbox() {
        if (navigation.top != Screen.Outbox) navigation.push(Screen.Outbox)
        update()
    }

    override fun openSettings() = openSettings(null)

    override fun openUpdates() = openSettings(SettingsPages.UPDATES)

    override fun openDrafts() {
        if (navigation.top != Screen.Drafts) navigation.push(Screen.Drafts)
        update()
    }

    /** A draft of the outbox or of the drafts page: it gets a writing state of its own, the old one may be closed. */
    fun openDraft(draftId: Long) {
        saved["composeSession"] = composeSession + 1
        saved[FROM_BUTTON] = null
        navigation.push(Screen.Compose(draftId))
        update()
    }

    /** One page of the outbox or the drafts is over. */
    fun closeBox() {
        if (navigation.top == Screen.Outbox || navigation.top == Screen.Drafts) {
            if (!navigation.pop()) navigation.reset(Screen.Inbox)
        }
        update()
    }

    private var creating = false

    /**
     * Opens a new draft above what is shown. [create] makes it; a second call while one is being made does nothing, so that
     * Ctrl+N twice in a row opens one screen. No draft (null) or a failure opens nothing. [fromButton]: see [composeFromButton].
     */
    fun openCompose(create: suspend () -> Long?) = openCompose(fromButton = false, create)

    fun openCompose(fromButton: Boolean, create: suspend () -> Long?) {
        if (creating) return
        creating = true
        viewModelScope.launch {
            try {
                val id = create()
                if (id != null) {
                    if (fromButton) saved[FROM_BUTTON] = id
                    navigation.push(Screen.Compose(id))
                    update()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nothing opens; the user may try again.
            } finally {
                creating = false
            }
        }
    }

    private val incoming = kotlinx.coroutines.sync.Mutex()

    /**
     * Opens the draft made from another app. A second one that comes while the first is made waits and opens after it; none is
     * dropped. A failure opens nothing.
     */
    fun openIncoming(create: suspend () -> Long?) {
        viewModelScope.launch {
            try {
                incoming.withLock {
                    val id = create()
                    if (id != null) {
                        navigation.push(Screen.Compose(id))
                        update()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nothing opens.
            }
        }
    }

    /**
     * The screen of the draft [draftId] is over: back to what was below it, or to the list. It may end a moment after another
     * screen came above it; then that one stays and the draft goes from below.
     */
    fun closeCompose(draftId: Long) {
        val screen = Screen.Compose(draftId)
        if (navigation.top != screen) navigation.remove(screen)
        else if (!navigation.pop()) navigation.reset(Screen.Inbox)
        update()
    }

    /** Back on the list: true if a screen below was shown again. */
    fun back(): Boolean = navigation.pop().also { update() }
}
