package com.prudii.mail.mail.pop3

import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State

enum class Pop3Keep { KEEP, AFTER_FETCH, AFTER_DAYS }

/** [days] 1..365, only for AFTER_DAYS. */
data class Pop3Rule(val keep: Pop3Keep = Pop3Keep.KEEP, val days: Int = 14, val withLocal: Boolean = false)

fun interface Pop3RuleLookup {
    suspend fun rule(accountId: String): Pop3Rule
}

private const val DAY_MILLIS = 24L * 60 * 60 * 1000

/**
 * Which numbers may go. Pure, no network. A number is only listed if every condition holds:
 * - its UIDL and its number are unique in [items] (a doubled UIDL keeps both),
 * - exactly the row of that UIDL is STORED, with mail, source, sha256 and fetch time written, [complete] confirms the
 *   source file, and the rule asks for it; or the row is a DELETED marker with sha256 and the rule has [Pop3Rule.withLocal].
 * OPEN, OLDER and TOO_LARGE rows never go. A DELETED marker without sha256 (a mail that was never fetched) never goes.
 * Rows that were matched again after new UIDLs ([Pop3MailEntity.matched]) are returned too; the caller compares them first.
 * The result is sorted by number.
 */
fun deletable(
    rule: Pop3Rule, items: List<Pop3Item>, rows: List<Pop3MailEntity>, now: Long, complete: (Pop3MailEntity) -> Boolean,
): List<Pop3Item> {
    val uidlCount = items.groupingBy { it.uidl }.eachCount()
    val numberCount = items.groupingBy { it.number }.eachCount()
    val byUidl = rows.filter { it.uidl != null }.groupBy { it.uidl }
    return items
        .filter { uidlCount[it.uidl] == 1 && numberCount[it.number] == 1 }
        .filter { item -> byUidl[item.uidl]?.singleOrNull()?.let { allowed(rule, it, now, complete) } == true }
        .sortedBy { it.number }
}

private fun allowed(rule: Pop3Rule, row: Pop3MailEntity, now: Long, complete: (Pop3MailEntity) -> Boolean): Boolean = when (row.state) {
    Pop3State.DELETED -> rule.withLocal && row.sha256 != null
    Pop3State.STORED -> {
        val fetchedAt = row.fetchedAt
        row.mailId != null && row.source != null && row.sha256 != null && fetchedAt != null &&
            due(rule, fetchedAt, now) && complete(row)
    }
    else -> false
}

private fun due(rule: Pop3Rule, fetchedAt: Long, now: Long): Boolean = when (rule.keep) {
    Pop3Keep.KEEP -> false
    Pop3Keep.AFTER_FETCH -> true
    Pop3Keep.AFTER_DAYS -> rule.days in 1..365 && now - fetchedAt >= rule.days * DAY_MILLIS
}
