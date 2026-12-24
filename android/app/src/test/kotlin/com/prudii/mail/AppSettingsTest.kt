package com.prudii.mail

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AppSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("app-settings", Context.MODE_PRIVATE)

    @Test
    fun defaults() {
        prefs.edit().clear().commit()
        val settings = AppSettings(context)
        assertEquals(DarkMode.SYSTEM, settings.darkMode)
        assertEquals(Accent.TERRACOTTA, settings.accent)
        assertEquals(SwipeAction.ARCHIVE, settings.swipeRight)
        assertEquals(SwipeAction.DELETE, settings.swipeLeft)
        assertTrue(settings.stripTracking)
        assertFalse(settings.remoteImages("a"))
        assertFalse(settings.hideStarredInInbox)
        assertEquals(listOf(false, true, false), listOf(settings.countAllFolders, settings.countCleanup, settings.countStarred))
        assertEquals(com.prudii.mail.data.MailSort.DATE_DESC, settings.mailSort)
        settings.mailSort = com.prudii.mail.data.MailSort.SUBJECT_ASC
        settings.countCleanup = false
        assertEquals(com.prudii.mail.data.MailSort.SUBJECT_ASC, AppSettings(context).mailSort)
        assertFalse(AppSettings(context).countCleanup)
        prefs.edit().putString("mail_sort", "RANDOM").commit()
        assertEquals(com.prudii.mail.data.MailSort.DATE_DESC, AppSettings(context).mailSort)
    }

    @Test
    fun unknownValue() {
        prefs.edit().clear()
            .putString("dark_mode", "PURPLE").putString("palette", "NEON").putString("swipe_right", "EXPLODE")
            .putBoolean("swipe_left", true).commit()
        val settings = AppSettings(context)
        assertEquals(DarkMode.SYSTEM, settings.darkMode)
        assertEquals(Accent.TERRACOTTA, settings.accent)
        assertEquals(SwipeAction.ARCHIVE, settings.swipeRight)
        assertEquals(SwipeAction.DELETE, settings.swipeLeft)
    }

    @Test
    fun unknown_values_use_default() {
        prefs.edit().clear()
            .putString("accent_color", "NEON").putString("density", "TINY").putString("clock", "H99")
            .putBoolean("mail_text_size", true).commit()
        val settings = AppSettings(context)
        assertEquals(Accent.TERRACOTTA, settings.accent)
        assertEquals(Density.MEDIUM, settings.density)
        assertEquals(ClockMode.SYSTEM, settings.clock)
        assertEquals(MailTextSize.P100, settings.mailTextSize)
        settings.accent = Accent.TEAL
        settings.density = Density.COMPACT
        settings.clock = ClockMode.H24
        settings.mailTextSize = MailTextSize.P130
        val again = AppSettings(context)
        assertEquals(listOf(Accent.TEAL, Density.COMPACT, ClockMode.H24, MailTextSize.P130), listOf(again.accent, again.density, again.clock, again.mailTextSize))
    }

    @Test
    fun the_old_palette_key_still_counts() {
        prefs.edit().clear().putString("palette", "SYSTEM").commit()
        assertEquals(Accent.SYSTEM, AppSettings(context).accent)
        prefs.edit().putString("accent_color", "BLUE").commit()
        assertEquals(Accent.BLUE, AppSettings(context).accent)
    }

    @Test
    fun aChangeIsAnnounced() {
        val settings = AppSettings(context)
        val before = settings.changes.value
        settings.darkMode = DarkMode.DARK
        settings.setRemoteImages("a", true)
        assertEquals(DarkMode.DARK, settings.darkMode)
        assertTrue(settings.remoteImages("a"))
        assertTrue(settings.changes.value > before)
        settings.forget("a")
        assertFalse(settings.remoteImages("a"))
    }
    @Test
    fun senderRoundTrip() {
        prefs.edit().clear().commit()
        val settings = AppSettings(context)
        assertEquals(SenderSettings(), settings.sender("a"))
        settings.setSender("a", SenderSettings("Übung, Alex", "Gruß\nAlex", onNew = false, onReply = true))
        assertEquals(SenderSettings("Übung, Alex", "Gruß\nAlex", onNew = false, onReply = true), AppSettings(context).sender("a"))
        assertEquals(SenderSettings(), settings.sender("b"))
        assertEquals("Gruß\nAlex", settings.sender("a").signatureFor(com.prudii.mail.data.db.DraftKind.REPLY))
        assertEquals("", settings.sender("a").signatureFor(com.prudii.mail.data.db.DraftKind.NEW))
    }

    @Test
    fun nameIsCutAt100() {
        val settings = AppSettings(context)
        settings.setSender("a", SenderSettings(name = "n".repeat(300)))
        assertEquals(100, settings.sender("a").name.length)
    }

    @Test
    fun signatureKeepsItsLines() {
        val settings = AppSettings(context)
        settings.setSender("a", SenderSettings(signature = " Gruß\nAlex "))
        assertEquals(" Gruß\nAlex ", settings.sender("a").signature)
        assertEquals("Gruß\nAlex", settings.sender("a").signatureFor(com.prudii.mail.data.db.DraftKind.NEW))
    }

    @Test
    fun signatureIsCutAt2000() {
        prefs.edit().clear().commit()
        val settings = AppSettings(context)
        settings.setSender("a", SenderSettings(signature = "x".repeat(2500)))
        assertEquals(2000, settings.sender("a").signature.length)
    }

    @Test
    fun forgotten() {
        prefs.edit().clear().commit()
        val settings = AppSettings(context)
        settings.setSender("a", SenderSettings("Alex", "Gruß", onNew = false, onReply = false))
        settings.setSender("b", SenderSettings("Anna", "Hi", onNew = false, onReply = false))
        settings.forget("a")
        assertEquals(SenderSettings(), settings.sender("a"))
        assertTrue(prefs.all.keys.none { it.endsWith(":a") })
        assertEquals("Anna", settings.sender("b").name)
    }

    @Test
    fun senderToStringHidesText() {
        assertFalse(SenderSettings("Alex", "Gruß").toString().contains("Alex"))
    }
}
