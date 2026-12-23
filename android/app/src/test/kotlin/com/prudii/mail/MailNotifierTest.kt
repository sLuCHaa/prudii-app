package com.prudii.mail

import android.app.Notification
import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MailNotifierTest : com.prudii.mail.proto.ProtoTestBase() {
    private lateinit var settings: AppSettings
    private lateinit var notifier: MailNotifier

    @Before
    fun setUp() {
        settings = AppSettings(app)
        notifier = MailNotifier(app, settings)
    }

    private val active: List<StatusBarNotification>
        get() = app.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    private val notes get() = active.filter { it.tag.startsWith("mail:") }
    private val summaries get() = active.filter { it.tag.startsWith("mails:") }

    private fun note(id: Long, from: String = "Anna", subject: String = "Hello $id") =
        NewMailNote(id, from, "anna@example.test", subject, "preview $id", 1_000L + id)

    private fun text(n: StatusBarNotification, key: String) = n.notification.extras.getCharSequence(key)?.toString()

    @Test
    fun groupOfThree() {
        notifier.show("a", "Work", 0xFF0000, listOf(note(1), note(2), note(3)))
        assertEquals(3, notes.size)
        assertEquals(1, summaries.size)
        assertEquals("3 new mails", text(summaries.single(), Notification.EXTRA_TITLE))
        assertEquals(setOf("mails:a"), (notes + summaries).map { it.notification.group }.toSet())
    }

    @Test
    fun oneMailHasNoSummary() {
        notifier.show("a", "Work", 0, listOf(note(1)))
        assertEquals(1, notes.size)
        assertTrue(summaries.isEmpty())
        assertEquals("Anna", text(notes.single(), Notification.EXTRA_TITLE))
        assertEquals("Hello 1", text(notes.single(), Notification.EXTRA_TEXT))
    }

    @Test
    fun neverTwice() {
        val three = listOf(note(1), note(2), note(3))
        notifier.show("a", "Work", 0, three)
        // A crash between show and announced: the same mails come again.
        notifier.show("a", "Work", 0, three)
        assertEquals(3, notes.size)
        assertEquals("3 new mails", text(summaries.single(), Notification.EXTRA_TITLE))
        assertTrue(notes.all { it.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0 })
        assertTrue(summaries.single().notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun laterMailsJoinTheGroup() {
        notifier.show("a", "Work", 0, listOf(note(1)))
        notifier.show("a", "Work", 0, listOf(note(2)))
        assertEquals(2, notes.size)
        assertEquals("2 new mails", text(summaries.single(), Notification.EXTRA_TITLE))
    }

    @Test
    fun manyMails() {
        notifier.show("a", "Work", 0, (1L..200L).map { note(it) })
        assertEquals(10, notes.size)
        assertEquals("200 new mails", text(summaries.single(), Notification.EXTRA_TITLE))
        // The newest ones are shown.
        assertTrue(notes.all { it.tag.removePrefix("mail:").toLong() > 190 })
    }

    @Test
    fun lockScreen() {
        notifier.show("a", "anna@work.test", 0, listOf(note(1), note(2)))
        val all = notes + summaries
        for (n in all) {
            assertEquals(Notification.VISIBILITY_PRIVATE, n.notification.visibility)
            val public = notification(n).publicVersion
            assertNotNull(public)
            val shown = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT)
                .mapNotNull { public.extras.getCharSequence(it)?.toString() } + listOfNotNull(public.tickerText?.toString())
            for (secret in listOf("Anna", "anna@example.test", "Hello", "anna@work.test")) {
                assertFalse("$secret in $shown", shown.any { secret in it })
            }
        }
        assertNull(summaries.single().notification.tickerText)
        settings.lockScreenDetails = true
        notifier.show("a", "anna@work.test", 0, listOf(note(3)))
        // Notes shown later follow the new choice.
        assertTrue((notes.filter { it.tag == "mail:3" } + summaries).all { it.notification.visibility == Notification.VISIBILITY_PUBLIC })
    }

    private fun notification(n: StatusBarNotification) = n.notification

    @Test
    fun emptyFields() {
        notifier.show("a", "Work", 0, listOf(NewMailNote(1, "", "x@example.test", "", "", 5)))
        assertEquals("x@example.test", text(notes.single(), Notification.EXTRA_TITLE))
        assertEquals("(No subject)", text(notes.single(), Notification.EXTRA_TEXT))
    }

    @Test
    fun cancelTakesDownTheSummaryWithTheLastTwo() {
        notifier.show("a", "Work", 0, listOf(note(1), note(2), note(3)))
        notifier.cancel(listOf(1L))
        assertEquals(setOf(2L, 3L), notifier.shown()["a"])
        assertEquals("2 new mails", text(summaries.single(), Notification.EXTRA_TITLE))
        notifier.cancel(listOf(2L))
        assertEquals(setOf(3L), notifier.shown()["a"])
        assertTrue(summaries.isEmpty())
        notifier.cancel(listOf(3L, 99L))
        assertTrue(notifier.shown().isEmpty())
    }

    @Test
    fun shownIsByAccount() {
        notifier.show("a", "A", 0, listOf(note(1), note(2)))
        notifier.show("b", "B", 0, listOf(note(3)))
        assertEquals(mapOf("a" to setOf(1L, 2L), "b" to setOf(3L)), notifier.shown())
    }

    @Test
    fun forgetRemovesNotesChannelAndSettings() {
        settings.setNotify("a", false)
        notifier.show("a", "A", 0, listOf(note(1), note(2)))
        notifier.show("b", "B", 0, listOf(note(3)))
        notifier.forget("a")
        settings.forget("a")
        assertEquals(mapOf("b" to setOf(3L)), notifier.shown())
        assertTrue(summaries.isEmpty())
        val manager = app.getSystemService(NotificationManager::class.java)
        assertNull(manager.getNotificationChannel("mail:a"))
        assertNotNull(manager.getNotificationChannel("mail:b"))
        assertTrue(settings.notify("a"))
    }

    @Test
    fun settingsFallBackToDefaults() {
        assertTrue(settings.notify("x"))
        assertFalse(settings.lockScreenDetails)
        app.getSharedPreferences("app-settings", android.content.Context.MODE_PRIVATE).edit()
            .putString("notify:x", "maybe").putInt("lock_screen_details", 7).commit()
        assertTrue(settings.notify("x"))
        assertFalse(settings.lockScreenDetails)
    }
}
