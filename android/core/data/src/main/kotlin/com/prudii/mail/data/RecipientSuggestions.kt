package com.prudii.mail.data

import androidx.sqlite.db.SimpleSQLiteQuery
import com.prudii.mail.data.db.MailDao
import com.prudii.mail.rules.Recipient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


/**
 * Suggestions for the recipient field, from the mails of all accounts: the recipients of sent mail and the senders outside spam,
 * trash, sent and drafts. Not offered: the user's own addresses ([own] plus the senders of sent mail) and senders flagged as fraud.
 * Order: addresses written to before, then how often they occur, then the newest. Nothing here logs or throws with addresses.
 */
class RecipientSuggestions(
    private val dao: MailDao,
    private val own: suspend () -> Collection<String>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Candidate(var address: String, var name: String, var received: Int, var sent: Int, var last: Long) {
        override fun toString() = "Candidate(redacted)"
    }

    /** Never runs on the calling thread. */
    suspend fun suggest(typed: String, limit: Int = 8): List<Recipient> = withContext(dispatcher) {
        val tokens = typed.split(WHITESPACE).filter { it.isNotEmpty() }.map { it.lowercase() }
        if (tokens.isEmpty() || limit <= 0) return@withContext emptyList()
        val longest = tokens.maxBy { it.length }
        val like = likeOf(longest)
        val mine = (own() + dao.sentSenders()).map { it.trim().lowercase() }.toSet()
        val found = HashMap<String, Candidate>()
        for (s in dao.suggestSenders(like)) {
            val address = s.address
            if (address in mine || '@' !in address || !matches(tokens, s.name, address)) continue
            found[address] = Candidate(address, s.name.trim(), s.mails, 0, s.lastAt)
        }
        // Names are only known from received mail; their addresses may not contain what was typed, so sent mail is asked for them too.
        val byName = found.values.filter { longest !in it.address }.map { it.address }
        // Many such names: one pass over all sent mail is cheaper than as many patterns (and stays under the limit of bound values).
        val patterns = if (byName.size > MAX_PATTERNS) emptyList() else listOf(like) + byName.map { likeOf(it) }
        val filter = if (patterns.isEmpty()) "" else " AND (" + patterns.joinToString(" OR ") { "m.recipients LIKE ? ESCAPE '\\'" } + ")"
        val sql = "SELECT m.recipients AS recipients, m.receivedAt AS at FROM mails m JOIN folders f ON f.id = m.folderId WHERE f.role = 'SENT' AND " +
            com.prudii.mail.data.db.VISIBLE_M + filter
        for (hit in dao.sentTo(SimpleSQLiteQuery(sql, patterns.toTypedArray()))) {
            for (part in hit.recipients.split(',')) {
                val shown = part.trim()
                val key = shown.lowercase()
                if (key in mine || '@' !in key) continue
                val known = found[key]
                if (known != null) {
                    known.sent++
                    known.last = maxOf(known.last, hit.at)
                } else if (matches(tokens, "", key)) {
                    found[key] = Candidate(shown, "", 0, 1, hit.at)
                }
            }
        }
        found.values
            .sortedWith(
                compareByDescending<Candidate> { it.sent > 0 }.thenByDescending { it.received + it.sent }.thenByDescending { it.last }
                    .thenBy { it.address },
            )
            .take(limit)
            .map { Recipient(it.address, it.name) }
    }
}

private const val MAX_PATTERNS = 200

private val WHITESPACE = Regex("\\s+")

/** A LIKE pattern for "contains [token]": `%` and `_` are ordinary, letters beyond ASCII (which LIKE cannot fold) match any character. */
internal fun likeOf(token: String): String {
    val out = StringBuilder("%")
    token.codePoints().forEach { c ->
        when {
            c == '%'.code || c == '_'.code || c == '\\'.code -> out.append('\\').appendCodePoint(c)
            c > 127 -> out.append('_')
            else -> out.appendCodePoint(c)
        }
    }
    return out.append('%').toString()
}

/** Every token starts the address or one of the parts of the name. */
internal fun matches(tokens: List<String>, name: String, address: String): Boolean {
    val lowerAddress = address.lowercase()
    val words = name.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }
    return tokens.all { token -> lowerAddress.startsWith(token) || words.any { it.startsWith(token) } }
}

private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
