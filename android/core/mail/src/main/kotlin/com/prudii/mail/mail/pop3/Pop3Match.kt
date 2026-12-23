package com.prudii.mail.mail.pop3

/** A stored mail whose UIDL is gone from the server. [key] is the id of its row. */
data class MatchCandidate(val key: Long, val messageId: String?, val date: Long?, val sha256: String?) {
    override fun toString() = "MatchCandidate(redacted)"
}

sealed interface HeaderMatch {
    /** Exactly one stored mail has this Message-ID and date. */
    data class One(val key: Long) : HeaderMatch

    /** The headers do not decide: the source and its sha256 must. */
    data object NeedsSource : HeaderMatch

    data object None : HeaderMatch
}

/**
 * Message-ID and date together. How many stored mails fit counts over all of [candidates], also those in [claimed]:
 * a second mail with the same headers must not be taken for the first one's twin by chance.
 * Without a Message-ID the headers never decide.
 */
fun matchHeaders(messageId: String?, date: Long?, candidates: List<MatchCandidate>, claimed: Set<Long>): HeaderMatch {
    if (date == null) return HeaderMatch.None
    val fits = candidates.filter { it.messageId == messageId && it.date == date }
    return when {
        fits.isEmpty() -> HeaderMatch.None
        messageId == null || fits.size > 1 -> HeaderMatch.NeedsSource
        fits.single().key in claimed -> HeaderMatch.None
        else -> HeaderMatch.One(fits.single().key)
    }
}

/** The stored mail with the same bytes that nobody has claimed yet; of identical copies the first. */
fun matchSource(sha256: String, candidates: List<MatchCandidate>, claimed: Set<Long>): Long? =
    candidates.filter { it.sha256 == sha256 && it.key !in claimed }.minByOrNull { it.key }?.key
