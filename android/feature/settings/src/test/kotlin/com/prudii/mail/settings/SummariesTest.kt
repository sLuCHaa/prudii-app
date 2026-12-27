package com.prudii.mail.settings

import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.MailTextSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the overview says about each page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SummariesTest {
    private val texts: Resources get() = ApplicationProvider.getApplicationContext<android.content.Context>().resources

    private fun account(id: String, notify: Boolean = true, blocked: Boolean = false, images: Boolean = false) =
        SettingsAccount(id, id, "$id@example.org", 0, AccountKind.IMAP, notify, blocked, images, false)

    private fun state(vararg accounts: SettingsAccount, allowed: Boolean = true) = SettingsState(accounts.toList(), allowed, false)

    @Test
    fun inboxSaysWhatBothSwipesDo() {
        assertEquals("Right: Archive, left: Delete", inboxSummary(texts, Preferences()))
        assertEquals(
            "Right: Mark as read, left: Nothing",
            inboxSummary(texts, Preferences(swipeRight = SwipeAction.MARK_READ, swipeLeft = SwipeAction.NOTHING)),
        )
    }

    @Test
    fun readingCountsTheAccountsWithPictures() {
        val prefs = Preferences(mailTextSize = MailTextSize.P130)
        assertEquals("Text 130 %, pictures for 1 of 2 accounts", readingSummary(texts, prefs, listOf(account("a", images = true), account("b"))))
        assertEquals("Text 130 %, pictures for 0 of 1 account", readingSummary(texts, prefs, listOf(account("a"))))
        assertEquals("Text 130 %", readingSummary(texts, prefs, emptyList()))
    }

    @Test
    fun writingSaysHowLongAMailCanBeTakenBack() {
        val prefs = Preferences(composeSizePt = 12, undoSendSeconds = 10)
        val font = prefs.composeFont.label
        assertEquals("$font, 12 pt, 10 s to take back", writingSummary(texts, prefs))
        assertEquals("$font, 12 pt, sent at once", writingSummary(texts, prefs.copy(undoSendSeconds = 0)))
    }

    @Test
    fun appearanceSaysModeAndColour() {
        assertEquals("Follow the system, Prudii terracotta", lookSummary(texts, Preferences()))
        assertEquals("Light, Teal", lookSummary(texts, Preferences(darkMode = DarkMode.LIGHT, accent = Accent.TEAL)))
        assertEquals("Dark, From the wallpaper", lookSummary(texts, Preferences(darkMode = DarkMode.DARK, accent = Accent.SYSTEM)))
    }

    @Test
    fun onlyAccountsThatAndroidLetsThroughTellAboutMail() {
        val accounts = arrayOf(account("a"), account("b", blocked = true), account("c", notify = false))
        assertEquals("1 of 3 accounts tell about new mail", notificationsSummary(texts, state(*accounts), Preferences()))
        assertEquals("1 of 1 account tells about new mail", notificationsSummary(texts, state(account("a")), Preferences()))
    }

    @Test
    fun whatSilencesAllAccountsComesFirst() {
        val off = Preferences(allNotificationsOff = true)
        assertEquals("Not allowed", notificationsSummary(texts, state(account("a"), allowed = false), off))
        assertEquals("All off", notificationsSummary(texts, state(account("a")), off))
        assertEquals("Not allowed", notificationsSummary(texts, state(allowed = false), Preferences()))
        assertNull("without an account there is nothing to count", notificationsSummary(texts, state(), Preferences()))
    }

    @Test
    fun storageIsTheSumOfAllParts() {
        assertEquals("Measuring …", storageSummary(texts, null) { "$it B" })
        assertEquals("6 B on this device", storageSummary(texts, StorageUse(1, 2, 3)) { "$it B" })
    }

    @Test
    fun updatesNameTheNewVersionOnlyWhenThereIsOne() {
        assertEquals("Version 2.0 is available.", updateSummary(texts, "1.0", UpdateUi.Available("2.0", "")))
        for (other in listOf(UpdateUi.Idle, UpdateUi.Checking, UpdateUi.UpToDate, UpdateUi.CheckFailed, UpdateUi.Failed(UpdateFailure.NETWORK))) {
            assertEquals("Installed version: 1.0", updateSummary(texts, "1.0", other))
        }
    }

    @Test
    @Config(qualifiers = "ru")
    fun theNumberChoosesTheFormOfTheWord() {
        fun reading(count: Int) = readingSummary(texts, Preferences(), List(count) { account("$it") })
        assertEquals("Текст 100 %, картинки: 0 из 1 учётной записи", reading(1))
        assertEquals("Текст 100 %, картинки: 0 из 3 учётных записей", reading(3))
    }
}
