package com.prudii.mail.inbox

/** How long the finished card stays. */
internal const val CARD_LINGER_MILLIS = 4_000L

/** What the card says. [head]: the account in its first line; [next]: the first other account that waits. */
data class FirstFetchCard(val accounts: List<FirstFetch>, val head: FirstFetch, val next: String?, val done: Boolean) {
    val mails: Int get() = accounts.sumOf { it.mails }
}

private val ORDER = listOf(
    setOf(FetchPhase.SEARCHING, FetchPhase.RUNNING),
    setOf(FetchPhase.FAILED),
    setOf(FetchPhase.WAITING),
    setOf(FetchPhase.DONE),
)

/**
 * The card for [accounts] (the ones of the view), given the card as it was. Null if there is none to show: no account in
 * a first fetch, or only finished ones that were never shown.
 */
internal fun firstFetchCard(before: FirstFetchCard?, accounts: List<FirstFetch>): FirstFetchCard? {
    if (accounts.isEmpty()) return null
    val done = accounts.all { it.phase == FetchPhase.DONE }
    if (before == null && done) return null
    // The head stays while it loads, so that two big accounts do not make the first line jump.
    val kept = before?.head?.accountId?.let { id -> accounts.firstOrNull { it.accountId == id && it.phase in ORDER[0] } }
    val head = kept ?: ORDER.firstNotNullOf { group -> accounts.firstOrNull { it.phase in group } }
    val next = accounts.firstOrNull { it.accountId != head.accountId && it.phase == FetchPhase.WAITING }?.accountId
    return FirstFetchCard(accounts, head, next, done)
}
