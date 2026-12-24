package com.prudii.mail.inbox

import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailSort
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DateGroupsTest {
    private val zone = ZoneId.of("Europe/Berlin")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun check(expected: DateGroup, received: String, now: String) =
        assertEquals("$received at $now", expected, dateGroup(at(received), at(now), zone))

    @Test
    fun midnightSeparatesTheDays() {
        check(DateGroup.TODAY, "2027-01-15T00:00", "2027-01-15T00:01")
        check(DateGroup.YESTERDAY, "2027-01-14T23:59", "2027-01-15T00:01")
        check(DateGroup.YESTERDAY, "2027-01-14T00:00", "2027-01-15T23:59")
        check(DateGroup.LAST_WEEK, "2027-01-13T23:59", "2027-01-15T00:01")
    }

    @Test
    fun aShortOrLongDayCountsAsOne() {
        // 28 March 2027 has 23 hours, 31 October 2027 has 25.
        check(DateGroup.YESTERDAY, "2027-03-28T00:30", "2027-03-29T00:10")
        check(DateGroup.YESTERDAY, "2027-03-27T23:30", "2027-03-28T23:50")
        check(DateGroup.YESTERDAY, "2027-10-31T00:10", "2027-11-01T23:50")
        check(DateGroup.TODAY, "2027-10-31T00:10", "2027-10-31T23:50")
    }

    @Test
    fun theFutureIsToday() = check(DateGroup.TODAY, "2027-02-01T10:00", "2027-01-15T14:45")

    @Test
    fun aWeekEndsAfterSevenDays() {
        check(DateGroup.LAST_WEEK, "2027-01-08T00:00", "2027-01-15T14:45")
        check(DateGroup.OLDER, "2027-01-07T23:59", "2027-01-15T14:45")
    }

    @Test
    fun theZoneOfTheDeviceDecides() {
        val received = at("2027-01-15T00:30")
        val now = at("2027-01-15T14:45")
        assertEquals(DateGroup.YESTERDAY, dateGroup(received, now, ZoneId.of("UTC")))
    }

    private fun mail(group: DateGroup) = InboxItem.Mail(MailRow(1, "a", 0, "", "", "", "", 0, false, false, false, FolderRole.INBOX), group)

    @Test
    fun no_headers_when_sorted_by_sender() {
        val today = mail(DateGroup.TODAY)
        val older = mail(DateGroup.OLDER)
        for (sort in MailSort.entries) {
            val byDate = sort == MailSort.DATE_DESC || sort == MailSort.DATE_ASC
            assertEquals(sort.name, if (byDate) InboxItem.Header(DateGroup.TODAY) else null, separator(null, today, sort))
            assertEquals(sort.name, if (byDate) InboxItem.Header(DateGroup.OLDER) else null, separator(today, older, sort))
            assertEquals(sort.name, null, separator(today, today, sort))
            assertEquals(sort.name, null, separator(today, null, sort))
        }
    }
}
