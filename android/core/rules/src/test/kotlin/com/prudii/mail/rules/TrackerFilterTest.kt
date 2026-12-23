package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerFilterTest {
    @Test
    fun namesTheCompanyBehindADomainAndItsSubdomains() {
        assertEquals("Mailchimp", TrackerFilter.companyOf("list-manage.com"))
        assertEquals("Mailchimp", TrackerFilter.companyOf("us5.list-manage.com"))
    }

    @Test
    fun knowsNoCompanyForPrefixHitsAndUnknownDomains() {
        assertNull(TrackerFilter.companyOf("open.halde-shop.example"))
        assertNull(TrackerFilter.companyOf("halde-shop.example"))
    }

    @Test
    fun trackerByListOrByPrefix() {
        assertTrue(TrackerFilter.isTracker("https://click.sendgrid.net/img.png"))
        assertTrue(TrackerFilter.isTracker("https://open.halde-shop.example/o.gif"))
        assertTrue(TrackerFilter.isTracker("//img.halde-shop.example/hero.jpg"))
        assertFalse(TrackerFilter.isTracker("https://cdn.halde-shop.example/bg.png"))
        assertFalse(TrackerFilter.isTracker("not a url"))
    }

    @Test
    fun hostIsFoundWithUserInfoAndPort() {
        assertTrue(TrackerFilter.isTracker("https://user@list-manage.com:443/x"))
        assertEquals("list-manage.com", TrackerFilter.hostOf("HTTPS://User:pw@List-Manage.com:443/x?y"))
    }

    @Test
    fun theListIsLoadedFromTheDesktopFile() {
        assertTrue(TrackerFilter.size > 40)
    }
}
