package com.prudii.mail.reader

import com.prudii.mail.rules.BlockedTracker
import com.prudii.mail.rules.TrackerType
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackerLineTest {
    @Test
    fun anUnlistedPixelNamesItsAddress() {
        assertEquals("github.com", trackerLine(BlockedTracker(TrackerType.PIXEL, "github.com", null), "Unknown company"))
    }

    @Test
    fun aListedOneNamesCompanyAndAddress() {
        assertEquals("Mailchimp (us5.list-manage.com)", trackerLine(BlockedTracker(TrackerType.TRACKING_DOMAIN, "us5.list-manage.com", "Mailchimp"), "Unknown company"))
    }

    @Test
    fun withoutAnyAddressTheUnknownTextStays() {
        assertEquals("Unknown company", trackerLine(BlockedTracker(TrackerType.PIXEL, "", null), "Unknown company"))
    }
}
