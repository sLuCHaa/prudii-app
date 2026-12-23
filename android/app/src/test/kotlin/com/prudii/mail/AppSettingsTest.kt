package com.prudii.mail

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("app-settings", Context.MODE_PRIVATE)

    @Test
    fun defaults() {
        prefs.edit().clear().commit()
        val settings = AppSettings(context)
        assertEquals(DarkMode.SYSTEM, settings.darkMode)
        assertEquals(Palette.TERRACOTTA, settings.palette)
        assertEquals(SwipeAction.ARCHIVE, settings.swipeRight)
        assertEquals(SwipeAction.DELETE, settings.swipeLeft)
        assertTrue(settings.stripTracking)
        assertFalse(settings.remoteImages("a"))
    }

    @Test
    fun unknownValue() {
        prefs.edit().clear()
            .putString("dark_mode", "PURPLE").putString("palette", "NEON").putString("swipe_right", "EXPLODE")
            .putBoolean("swipe_left", true).commit()
        val settings = AppSettings(context)
        assertEquals(DarkMode.SYSTEM, settings.darkMode)
        assertEquals(Palette.TERRACOTTA, settings.palette)
        assertEquals(SwipeAction.ARCHIVE, settings.swipeRight)
        assertEquals(SwipeAction.DELETE, settings.swipeLeft)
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
}
