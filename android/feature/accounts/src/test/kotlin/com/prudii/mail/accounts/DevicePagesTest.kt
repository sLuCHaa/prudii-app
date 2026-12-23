package com.prudii.mail.accounts

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.sync.SlowReason
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private val SIZES = listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1280dp-h800dp-land")

private class FakeSettings : DeviceSettings {
    var battery = 0
    var sleep = 0
    var notifications = 0
    var opens = true

    override fun askForBattery() = opens.also { battery++ }

    override fun openSleepSettings() = opens.also { sleep++ }

    override fun openNotificationSettings() = opens.also { notifications++ }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DevicePagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dispatcher = UnconfinedTestDispatcher()
    private val host = FakeAccountsHost()
    private val settings = FakeSettings()
    private lateinit var model: SetupViewModel
    private var closed = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        host.list.value = listOf(account())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun account(kind: AccountKind = AccountKind.IMAP, mode: SyncMode = SyncMode.INSTANT) = AccountUi(
        id = "id", title = "Privat", address = "me@example.test", kind = kind, presetId = "custom",
        color = 0xFF3B82F6.toInt(), user = "me@example.test",
        incoming = ServerDraft("imap.example.test", 993, MailSecurity.TLS), smtp = null, pop3Rule = Pop3Rule(),
        appPassword = false, mode = mode, minutesNow = null, slower = null, needsLogin = false,
        loginSince = null, fetching = false, failing = false,
    )

    private fun device(
        notifications: Boolean = true,
        unrestricted: Boolean = true,
        samsung: Boolean = false,
        samsungDone: Boolean = true,
    ) = host.deviceState.value.copy(
        notificationsAllowed = notifications, unrestricted = unrestricted, samsung = samsung, samsungDone = samsungDone,
    )

    /** A saved account, at the fetch page. */
    private fun atFetch(preset: String = "gmx"): SetupViewModel {
        host.list.value = listOf(account())
        return SetupViewModel(host, SavedStateHandle()) { "id" }.also {
            it.choose(preset)
            it.setAddress("me@example.test")
            it.setPassword("secret")
            it.next()
            assertEquals(SetupPage.FETCH, it.state.value.page)
            model = it
        }
    }

    private fun activity(): Activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private val now get() = model.state.value

    // --- which pages ---

    @Test
    fun pagesOnlyIfNeeded() {
        for (allowed in listOf(true, false)) for (free in listOf(true, false)) for (samsung in listOf(true, false)) {
            for (done in listOf(true, false)) for (mode in SyncMode.entries) {
                val state = device(allowed, free, samsung, done)
                val expected = buildList {
                    if (!allowed) add(SetupPage.NOTIFICATIONS)
                    if (!free && mode != SyncMode.MANUAL) add(SetupPage.BATTERY)
                    if (samsung && !done) add(SetupPage.SAMSUNG)
                }
                assertEquals("$allowed $free $samsung $done $mode", expected, devicePages(state, mode))
            }
        }
        // Nothing to do: the setup is over after the fetch page.
        assertEquals(emptyList<SetupPage>(), devicePages(device(), SyncMode.INSTANT))
        assertEquals(SetupPage.NOTIFICATIONS, nextDevicePage(SetupPage.FETCH, device(false, false), SyncMode.INSTANT))
        assertEquals(SetupPage.BATTERY, nextDevicePage(SetupPage.NOTIFICATIONS, device(false, false), SyncMode.INSTANT))
        assertNull(nextDevicePage(SetupPage.BATTERY, device(false, false), SyncMode.INSTANT))
    }

    @Test
    fun walkThroughAllPages() {
        host.deviceState.value = device(notifications = false, unrestricted = false, samsung = true, samsungDone = false)
        val m = atFetch()
        assertFalse(now.finished)
        m.next()
        assertEquals(SetupPage.NOTIFICATIONS, now.page)
        m.skip()
        assertEquals(SetupPage.BATTERY, now.page)
        // The battery is freed on the way to the next page: Samsung asks for its list, too.
        host.deviceState.value = device(notifications = false, unrestricted = true, samsung = true, samsungDone = false)
        m.skip()
        assertEquals(SetupPage.SAMSUNG, now.page)
        m.samsungDone()
        assertEquals(1, host.samsungDoneCalls)
        assertTrue(now.finished)
    }

    @Test
    fun manualSkipsTheBattery() {
        host.deviceState.value = device(unrestricted = false)
        val m = atFetch()
        m.setMode(SyncMode.MANUAL)
        assertEquals(listOf("id" to SyncMode.MANUAL), host.modes)
        m.next()
        assertTrue(now.finished)
    }

    @Test
    fun nothingNeededFinishesAtOnce() {
        val m = atFetch()
        m.next()
        assertTrue(now.finished)
        assertEquals(SetupPage.FETCH, now.page)
    }

    @Test
    fun laterAccountsAreNotAskedAgain() {
        host.deviceState.value = device(unrestricted = false, samsung = true, samsungDone = true)
        val first = atFetch()
        first.next()
        assertEquals(SetupPage.BATTERY, now.page)
        // Freed and confirmed: the next account goes straight past all of it.
        host.deviceState.value = device()
        val second = atFetch()
        second.next()
        assertTrue(now.finished)
    }

    // --- coming back from the settings ---

    @Test
    fun backFromSettings() {
        host.deviceState.value = device(unrestricted = false)
        val m = atFetch()
        m.next()
        assertEquals(SetupPage.BATTERY, now.page)

        // Granted: on to the next page by itself.
        m.settingsOpened(true)
        host.whileRefreshing = { host.deviceState.value = device(unrestricted = true) }
        m.resumed()
        assertTrue(host.refreshes > 0)
        assertTrue(now.finished)
    }

    @Test
    fun backFromSettingsRefused() {
        host.deviceState.value = device(unrestricted = false, samsung = true, samsungDone = true)
        val m = atFetch()
        m.next()
        m.settingsOpened(true)
        m.resumed()
        // Refused: the page stays, "Not now" goes on.
        assertEquals(SetupPage.BATTERY, now.page)
        assertFalse(now.finished)
        m.skip()
        assertTrue(now.finished)
    }

    @Test
    fun resumingWithoutHavingOpenedAnythingDoesNothing() {
        host.deviceState.value = device(unrestricted = false)
        val m = atFetch()
        m.next()
        host.deviceState.value = device(unrestricted = true)
        m.resumed()
        assertEquals(SetupPage.BATTERY, now.page)
    }

    @Test
    fun settingsThatDoNotOpen() {
        host.deviceState.value = device(unrestricted = false)
        val m = atFetch()
        m.next()
        m.settingsOpened(false)
        assertEquals(DeviceNote.SETTINGS_MISSING, now.deviceNote)
        assertEquals(SetupPage.BATTERY, now.page)
        m.skip()
        assertNull(now.deviceNote)
        assertTrue(now.finished)
    }

    @Test
    fun notificationsDeniedTwice() {
        host.deviceState.value = device(notifications = false)
        val m = atFetch()
        m.next()
        assertEquals(SetupPage.NOTIFICATIONS, now.page)

        // The first "no": the system asks again next time.
        m.notificationAnswer(granted = false, mayAskAgain = true)
        assertFalse(now.notificationsBlocked)
        assertEquals(SetupPage.NOTIFICATIONS, now.page)

        // The second: Android does not ask any more, the button opens the settings.
        m.notificationAnswer(granted = false, mayAskAgain = false)
        assertTrue(now.notificationsBlocked)
        assertEquals(SetupPage.NOTIFICATIONS, now.page)

        // Allowed in the settings: on by itself.
        m.settingsOpened(true)
        host.whileRefreshing = { host.deviceState.value = device(notifications = true) }
        m.resumed()
        assertTrue(now.finished)
    }

    @Test
    fun notificationsGranted() {
        host.deviceState.value = device(notifications = false)
        val m = atFetch()
        m.next()
        host.whileRefreshing = { host.deviceState.value = device(notifications = true) }
        m.notificationAnswer(granted = true, mayAskAgain = true)
        assertTrue(now.finished)
    }

    @Test
    fun backOnADevicePageSkipsIt() {
        host.deviceState.value = device(notifications = false, unrestricted = false)
        val m = atFetch()
        m.next()
        assertTrue(m.back())
        assertEquals(SetupPage.BATTERY, now.page)
        assertTrue(m.back())
        assertTrue(now.finished)
    }

    // --- the fetch page ---

    @Test
    fun theModeIsSavedAtOnce() {
        val m = atFetch()
        m.setMode(SyncMode.EVERY_30)
        assertEquals(listOf("id" to SyncMode.EVERY_30), host.modes)
    }

    @Test
    fun outlookAsksForTheRight() {
        val m = atFetch()
        m.askForImap(activity())
        assertEquals(listOf("id"), host.imapAsks)
        assertNull(now.deviceNote)

        host.imapGranted = false
        m.askForImap(activity())
        assertEquals(DeviceNote.IMAP_FAILED, now.deviceNote)
        // "Next" always works.
        m.next()
        assertTrue(now.finished)
    }

    // --- on screen ---

    private fun draw(size: String = SIZES.first(), fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers("+$size")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { SetupRoute(shown, onClose = { closed++ }, settings = settings) } }
        }
        compose.waitForIdle()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun part(text: String) = compose.onNode(hasText(text, substring = true))
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun fetchPage() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            atFetch()
            draw(size, scale)
            text("Wie schnell sollen neue Mails da sein?").assertExists()
            part("Vorschlag für dieses Konto").assertExists()
            part("Jedes Konto hat seine eigene Einstellung").assertExists()
            button("Weiter").assertIsDisplayed()
            assertEquals(0, closed)
        }
    }

    @Test
    fun outlookWithoutImap() {
        host.list.value = listOf(
            account(AccountKind.OUTLOOK).copy(minutesNow = 2, slower = SlowReason.NO_IDLE),
        )
        val m = SetupViewModel(host, SavedStateHandle()) { "id" }
        m.choose("microsoft")
        m.signInWithMicrosoft(activity())
        model = m
        assertEquals(SetupPage.FETCH, now.page)
        draw()

        part("Zurzeit alle 2 Minuten").assertExists()
        compose.onNodeWithText("So geht es").performScrollTo().performClick()
        part("Einstellungen → E-Mail → Weiterleitung und IMAP").assertExists()
        button("IMAP erlauben").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("id"), host.imapAsks)

        // Refused: a note, and "Next" still works.
        host.imapGranted = false
        button("IMAP erlauben").performScrollTo().performClick()
        compose.waitForIdle()
        part("Das hat nicht geklappt").assertExists()
        button("Weiter").performClick()
        compose.waitForIdle()
        assertTrue(now.finished)
        assertEquals(1, closed)
    }

    @Test
    fun batteryPage() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            host.deviceState.value = device(unrestricted = false)
            atFetch().next()
            draw(size, scale)
            text("Darf Prudii im Hintergrund arbeiten?").assertExists()
            part("Mit Freigabe").assertExists()
            part("Ohne Freigabe").assertExists()
            button("Akku freigeben").assertIsDisplayed()
            button("Nicht jetzt").assertIsDisplayed()
        }
        button("Akku freigeben").performClick()
        assertEquals(1, settings.battery)
        // Nothing was freed: the page stays; "Not now" goes on.
        model.resumed()
        compose.waitForIdle()
        text("Darf Prudii im Hintergrund arbeiten?").assertExists()
        button("Nicht jetzt").performClick()
        compose.waitForIdle()
        assertTrue(now.finished)
        assertEquals(1, closed)
    }

    @Test
    fun batterySettingsDoNotOpen() {
        host.deviceState.value = device(unrestricted = false)
        atFetch().next()
        settings.opens = false
        draw()
        button("Akku freigeben").performClick()
        compose.waitForIdle()
        part("Einstellungen → Apps → Prudii Mail → Akku").assertExists()
        text("Darf Prudii im Hintergrund arbeiten?").assertExists()
    }

    @Test
    fun notificationsPageWhenBlocked() {
        host.deviceState.value = device(notifications = false)
        atFetch().next()
        model.notificationAnswer(granted = false, mayAskAgain = false)
        draw()
        part("Android fragt nicht noch einmal").assertExists()
        button("Einstellungen öffnen").performClick()
        assertEquals(1, settings.notifications)
        button("Nicht jetzt").performClick()
        compose.waitForIdle()
        assertTrue(now.finished)
    }

    @Test
    fun samsungPage() {
        for ((size, scale) in listOf(SIZES[0] to 1f, SIZES[1] to 1f, SIZES[2] to 1f, SIZES[0] to 2f)) {
            host.deviceState.value = device(samsung = true, samsungDone = false)
            atFetch().next()
            draw(size, scale)
            text("Trage Prudii bei „Nie in den Standby“ ein").assertExists()
            part("Auf das Plus tippen").assertExists()
            part("Fehlt Prudii in der Liste, tippe auf Später. Die Akku-Freigabe wirkt trotzdem.").assertExists()
            button("Erledigt").assertIsDisplayed()
            button("Später").assertIsDisplayed()
        }
        button("Einstellungen öffnen").performScrollTo().performClick()
        assertEquals(1, settings.sleep)

        // "Later": nothing is remembered, so the next account asks again.
        button("Später").performClick()
        compose.waitForIdle()
        assertEquals(0, host.samsungDoneCalls)
        assertTrue(now.finished)
    }

    @Test
    fun samsungDone() {
        host.deviceState.value = device(samsung = true, samsungDone = false)
        atFetch().next()
        draw()
        button("Erledigt").performClick()
        compose.waitForIdle()
        assertEquals(1, host.samsungDoneCalls)
        assertTrue(now.finished)
        assertEquals(1, closed)
    }
}
