package com.prudii.mail.inbox

import android.content.Context
import android.text.format.DateUtils
import com.prudii.mail.ui.ClockMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.Formatter
import java.util.Locale

private const val DATE = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH

/** Follows the language and the 12 or 24 hours of the device. */
internal class MailTime(
    private val context: Context,
    private val today: LocalDate,
    private val zone: ZoneId,
    private val mode: ClockMode = ClockMode.SYSTEM,
) {
    fun clock(at: Long) = format(at, DateUtils.FORMAT_SHOW_TIME)

    /** The clock alone would be misleading on another day. */
    fun moment(at: Long) =
        if (dayOf(at, zone) == today) clock(at) else format(at, DATE or DateUtils.FORMAT_SHOW_TIME)

    /** "2 minutes ago" in the language of the device. */
    fun ago(at: Long, now: Long = System.currentTimeMillis()): String =
        DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

    fun inList(at: Long, group: DateGroup) = when (group) {
        DateGroup.TODAY -> if (dayOf(at, zone) == today) clock(at) else format(at, DATE)
        DateGroup.YESTERDAY -> context.getString(R.string.group_yesterday)
        DateGroup.LAST_WEEK -> format(at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
        DateGroup.OLDER -> format(at, DATE)
    }

    private fun format(at: Long, flags: Int): String =
        DateUtils.formatDateRange(context, Formatter(Locale.getDefault()), at, at, flags or hours(), zone.id).toString()

    /** FORMAT_12HOUR and FORMAT_24HOUR only count together with the time. */
    private fun hours() = when (mode) {
        ClockMode.SYSTEM -> 0
        ClockMode.H12 -> DateUtils.FORMAT_12HOUR
        ClockMode.H24 -> DateUtils.FORMAT_24HOUR
    }
}
