package com.prudii.mail.inbox

import com.prudii.mail.data.MailSort
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class DateGroup { TODAY, YESTERDAY, LAST_WEEK, OLDER }

/** Counts days of the calendar, so a day with 23 or 25 hours is one day. The future is today. */
fun dateGroup(receivedAt: Long, now: Long, zone: ZoneId): DateGroup {
    val days = ChronoUnit.DAYS.between(dayOf(receivedAt, zone), dayOf(now, zone))
    return when {
        days <= 0 -> DateGroup.TODAY
        days == 1L -> DateGroup.YESTERDAY
        days <= 7 -> DateGroup.LAST_WEEK
        else -> DateGroup.OLDER
    }
}

internal fun dayOf(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** The day header between two neighbours of a list; only a list by date has them. */
internal fun separator(before: InboxItem?, after: InboxItem?, sort: MailSort): InboxItem.Header? {
    val byDate = sort == MailSort.DATE_DESC || sort == MailSort.DATE_ASC
    return if (!byDate || after !is InboxItem.Mail || (before as? InboxItem.Mail)?.group == after.group) null else InboxItem.Header(after.group)
}
