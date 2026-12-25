package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.settings.SettingsPages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface Screen {
    data object Inbox : Screen
    data object Search : Screen
    data class Settings(val page: String?) : Screen
    /** The account [id], opened at [entry]. */
    data class Accounts(val id: String, val entry: AccountEntry = AccountEntry.SIGN_IN) : Screen
    data object Setup : Screen
    data class Compose(val draftId: Long) : Screen
    data object Outbox : Screen
    data object Drafts : Screen
}

private const val STACK = "screenStack"

/** The overview of the settings. */
internal val Screen.isOverview: Boolean get() = this is Screen.Settings && SettingsPages.canonical(page) == null

/** Where the screens on top begin that belong to the settings: on a wide screen they are one place. Null: another screen is on top. */
internal fun runStart(stack: List<Screen>): Int? =
    (stack.indexOfLast { it !is Screen.Settings && it !is Screen.Accounts } + 1).takeIf { it < stack.size }

/** One page back in [run] beside the overview, which is never a page of its own there. Empty: "back" leaves the settings. */
internal fun backInRun(run: List<Screen>): List<Screen> = run.dropLast(1).let { if (it.lastOrNull()?.isOverview == true) it.dropLast(1) else it }

/** [stack] after [screen] was chosen in the overview: it lies right above that, instead of what was open there. */
internal fun chosenFromHome(stack: List<Screen>, screen: Screen): List<Screen> {
    val start = runStart(stack) ?: return stack + screen
    val overview = (start..stack.lastIndex).firstOrNull { stack[it].isOverview }
    return if (overview != null) stack.take(overview + 1) + screen else stack.take(start) + Screen.Settings(null) + screen
}

private val ACCOUNT_KEYS = mapOf(
    AccountEntry.SIGN_IN to "accounts:", AccountEntry.SIGNATURE to "accountsig:",
    AccountEntry.ACCOUNT to "account:", AccountEntry.FETCH to "accountfetch:",
)

/**
 * The screens the user went through, the last one is shown. Back goes to the one before. It is saved, so that the
 * stack survives a turn of the screen and the end of the process. The stack is never empty.
 */
class MailNavigation(private val saved: SavedStateHandle, first: Screen = Screen.Inbox) {
    private val state = MutableStateFlow(
        saved.get<ArrayList<String>>(STACK)?.mapNotNull(::decode)?.takeIf { it.isNotEmpty() } ?: listOf(first),
    )

    val stack: StateFlow<List<Screen>> = state.asStateFlow()
    val top: Screen get() = state.value.last()

    /** Shows [screen] above the others; nothing happens if it is shown already. */
    fun push(screen: Screen) {
        if (top != screen) set(state.value + screen)
    }

    /** Leaves the shown screen. True if there was one to go back to. */
    fun pop(): Boolean {
        if (state.value.size < 2) return false
        set(state.value.dropLast(1))
        return true
    }

    /** Takes [screen] out, wherever it lies; the first one stays. */
    fun remove(screen: Screen) {
        val at = state.value.lastIndexOf(screen)
        if (at > 0) set(state.value.filterIndexed { i, _ -> i != at })
    }

    /** Back to the first screen of the stack, then [screen] above it. */
    fun reset(screen: Screen) = set(if (screen == Screen.Inbox) listOf(Screen.Inbox) else listOf(Screen.Inbox, screen))

    /** Takes the screens off the top as long as [drop] says so; the first one stays. */
    fun popWhile(drop: (Screen) -> Boolean) {
        var list = state.value
        while (list.size > 1 && drop(list.last())) list = list.dropLast(1)
        set(list)
    }

    /** Shows what [change] makes of the stack; nothing happens if that is empty. */
    fun change(change: (List<Screen>) -> List<Screen>) {
        change(state.value).takeIf { it.isNotEmpty() }?.let(::set)
    }

    private fun set(list: List<Screen>) {
        state.value = list
        saved[STACK] = ArrayList(list.map(::encode))
    }

    /** How [screen] is written down. */
    fun encode(screen: Screen): String = when (screen) {
        Screen.Inbox -> "inbox"
        Screen.Search -> "search"
        Screen.Setup -> "setup"
        is Screen.Settings -> "settings:" + screen.page.orEmpty()
        is Screen.Accounts -> ACCOUNT_KEYS.getValue(screen.entry) + screen.id
        is Screen.Compose -> "compose:" + screen.draftId
        Screen.Outbox -> "outbox"
        Screen.Drafts -> "drafts"
    }

    private fun decode(text: String): Screen? = when {
        text == "inbox" -> Screen.Inbox
        text == "search" -> Screen.Search
        text == "setup" -> Screen.Setup
        text == "outbox" -> Screen.Outbox
        text == "drafts" -> Screen.Drafts
        text.startsWith("compose:") -> text.removePrefix("compose:").toLongOrNull()?.let { Screen.Compose(it) }
        text.startsWith("settings:") -> Screen.Settings(text.removePrefix("settings:").ifEmpty { null })
        else -> ACCOUNT_KEYS.entries.firstOrNull { text.startsWith(it.value) }?.let { (entry, key) ->
            val id = text.removePrefix(key).ifEmpty { null }
            // A saved list of accounts (no account) is the overview of the settings now.
            if (id == null) (Screen.Settings(null).takeIf { entry == AccountEntry.SIGN_IN }) else Screen.Accounts(id, entry)
        }
    }
}
