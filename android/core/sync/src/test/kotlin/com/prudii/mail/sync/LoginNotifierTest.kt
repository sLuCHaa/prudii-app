package com.prudii.mail.sync

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class LoginNotifierTest : SyncTestBase() {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val shown get() = manager.activeNotifications.filter { it.tag?.startsWith("login:") == true }

    private fun notifier() = LoginNotifier(
        app,
        title = { if (it == "gone") null else "Name of $it" },
        open = { id ->
            PendingIntent.getActivity(
                app, id.hashCode(), Intent("open").putExtra("openAccount", id), PendingIntent.FLAG_IMMUTABLE,
            )
        },
    )

    private fun store(n: LoginNotifier = notifier()) = SyncPauseStore(app, { now }) { id, needed ->
        if (needed) n.show(id) else n.cancel(id)
    }

    @Test
    fun onlyOnce() {
        val pauses = store()
        repeat(3) { pauses.pauseForLogin("a", 0) }
        assertEquals(1, shown.size)
        assertEquals("login:a", shown.single().tag)

        // A new process: the refusal is remembered, nothing is announced again.
        manager.cancelAll()
        repeat(2) { store().pauseForLogin("a", 0) }
        assertEquals(0, shown.size)
    }

    @Test
    fun staleVersionDoesNotNotify() {
        val pauses = store()
        pauses.loginChanged("a")
        pauses.pauseForLogin("a", 0)
        assertEquals(0, shown.size)
    }

    @Test
    fun goesAway() {
        val pauses = store()
        pauses.pauseForLogin("a", 0)
        pauses.loginChanged("a")
        assertEquals(0, shown.size)

        pauses.pauseForLogin("a", 1)
        pauses.pauseForLogin("a", 1)
        assertEquals(1, shown.size)
    }

    @Test
    fun twoAccounts() {
        val pauses = store()
        pauses.pauseForLogin("a", 0)
        pauses.pauseForLogin("b", 0)
        assertEquals(setOf("login:a", "login:b"), shown.map { it.tag }.toSet())
    }

    @Test
    fun lockScreenHasNoAccountName() {
        store().pauseForLogin("a", 0)
        val n = shown.single().notification
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        val public = n.publicVersion
        assertNotNull(public)
        val text = public.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals(app.getString(R.string.login_needed_public), text)
        assertFalse(public.extras.keySet().any { public.extras.get(it)?.toString()?.contains("Name of") == true })
        assertEquals("login", n.channelId)
    }

    @Test
    fun notAllowed() {
        shadowOf(manager).setNotificationsEnabled(false)
        val pauses = store()
        pauses.pauseForLogin("a", 0)
        assertTrue(pauses.needsLogin("a"))
        assertEquals(0, shown.size)
    }

    @Test
    fun aFailingCallbackDoesNotLoseThePause() {
        val pauses = SyncPauseStore(app, { now }) { _, _ -> error("boom") }
        pauses.pauseForLogin("a", 0)
        assertTrue(pauses.needsLogin("a"))
    }
}
