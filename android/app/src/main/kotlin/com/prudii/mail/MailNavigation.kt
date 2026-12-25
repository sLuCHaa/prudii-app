package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface Screen {
    data object Inbox : Screen
    data object Search : Screen
    data class Settings(val page: String?) : Screen
    /** [id] with [signature]: the signature page of that account; without: "Sign in again" of it. */
    data class Accounts(val id: String?, val signature: Boolean = false) : Screen
    data object Setup : Screen
    data class Compose(val draftId: Long) : Screen
    data object Outbox : Screen
    data object Drafts : Screen
}

private const val STACK = "screenStack"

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

    private fun set(list: List<Screen>) {
        state.value = list
        saved[STACK] = ArrayList(list.map(::encode))
    }

    private fun encode(screen: Screen): String = when (screen) {
        Screen.Inbox -> "inbox"
        Screen.Search -> "search"
        Screen.Setup -> "setup"
        is Screen.Settings -> "settings:" + screen.page.orEmpty()
        is Screen.Accounts -> (if (screen.signature) "accountsig:" else "accounts:") + screen.id.orEmpty()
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
        text.startsWith("accountsig:") -> Screen.Accounts(text.removePrefix("accountsig:").ifEmpty { null }, signature = true)
        text.startsWith("accounts:") -> Screen.Accounts(text.removePrefix("accounts:").ifEmpty { null })
        else -> null
    }
}
