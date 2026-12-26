package com.prudii.mail.inbox

import androidx.compose.material3.adaptive.HingeInfo
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class MailLayoutTest : LayoutTest() {
    private fun mailbox() = seed {
        val folders = twoAccounts()
        mail(folders.getValue("a"), "Hallenzeiten", text = "Dienstags um 19 Uhr")
        mail(folders.getValue("b"), "Kursplan", text = "Anbei der Plan")
    }

    private fun assertOneColumn() {
        label("Alle Posteingänge, 2 ungelesen").assertIsNotDisplayed()
        text("Keine Mail geöffnet").assertDoesNotExist()
        mail("Hallenzeiten").tap()
        text("Dienstags um 19 Uhr").assertIsDisplayed()
        mail("Kursplan").assertDoesNotExist()
        label("Zurück").tap()
        mail("Kursplan").assertIsDisplayed()
        text("Dienstags um 19 Uhr").assertDoesNotExist()
    }

    private fun assertListAndMail() {
        text("Keine Mail geöffnet").assertIsDisplayed()
        mail("Hallenzeiten").tap()
        text("Dienstags um 19 Uhr").assertIsDisplayed()
        mail("Kursplan").assertIsDisplayed()
        mail("Hallenzeiten").assertIsSelected()
        label("Zurück").assertDoesNotExist()
        assertTrue(mail("Kursplan").getUnclippedBoundsInRoot().right <= text("Dienstags um 19 Uhr").getUnclippedBoundsInRoot().left)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phone() {
        mailbox()
        show()
        assertOneColumn()
    }

    @Test
    @Config(qualifiers = "de-w700dp-h500dp-land")
    fun splitScreen() {
        mailbox()
        show()
        assertOneColumn()
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun tabletAcross() {
        mailbox()
        show()
        label("Alle Posteingänge, 2 ungelesen").assertIsDisplayed()
        assertFalse(isTab("Alle Posteingänge, 2 ungelesen"))
        assertListAndMail()
        // The menu unfolds the rail; the mail stays.
        label("Menü").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        openMenu()
        label("Menü").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        compose.onAllNodes(hasText("Alle Posteingänge")).assertCountEquals(2)
        text("Dienstags um 19 Uhr").assertIsDisplayed()
        openMenu()
        compose.onAllNodes(hasText("Alle Posteingänge")).assertCountEquals(1)
        label("Konten und Abruf").assertDoesNotExist()
        label("Einstellungen").tap()
        assertEquals(listOf("openSettings"), host.calls)
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun tabletUpright() {
        mailbox()
        show()
        label("Alle Posteingänge, 2 ungelesen").assertIsNotDisplayed()
        assertListAndMail()
        openMenu()
        label("Alle Posteingänge, 1 ungelesen").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de-w700dp-h900dp-port")
    fun nothingLiesUnderAHinge() {
        mailbox()
        posture = Posture(hingeList = listOf(HingeInfo(Rect(400f, 0f, 440f, 900f), false, true, true, true)))
        show()
        assertListAndMail()
        assertTrue(mail("Kursplan").getUnclippedBoundsInRoot().right <= 400.dp)
        assertTrue(text("Dienstags um 19 Uhr").getUnclippedBoundsInRoot().left >= 440.dp)
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun turningKeepsMailFolderFilterAndPlace() {
        lateinit var scope: MailScope
        seed {
            val folder = twoAccounts().getValue("b-own")
            scope = MailScope.Folder(folder.id)
            for (number in 1..200) mail(folder, "Mail $number,")
        }
        show()
        model.open(scope)
        model.setFilter(MailFilter.UNREAD)
        compose.waitForIdle()
        list().performScrollToIndex(120)
        compose.waitForIdle()
        list().performScrollToIndex(120)
        compose.waitForIdle()
        mail("Mail 121,").tap()
        fun assertKept(twoPanes: Boolean) {
            val state = model.state.value!!
            assertEquals(scope, state.scope)
            assertEquals(MailFilter.UNREAD, state.filter)
            title("Mail 121,").assertIsDisplayed()
            if (twoPanes) mail("Mail 123,").assertIsDisplayed()
        }
        assertKept(true)
        turn(UPRIGHT)
        assertKept(true)
        turn(PHONE)
        assertKept(false)
        restart()
        assertKept(false)
        turn(ACROSS)
        assertKept(true)
        turn(PHONE)
        back()
        mail("Mail 123,").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun everyFolderAndFilterKeepsItsPlace() {
        lateinit var own: MailScope
        seed {
            val folders = twoAccounts()
            own = MailScope.Folder(folders.getValue("b-own").id)
            for (number in 1..100) {
                mail(folders.getValue("a"), "Mail $number,")
                mail(folders.getValue("b-own"), "Messe $number,")
            }
        }
        show()
        fun scroll(index: Int) = repeat(2) {
            list().performScrollToIndex(index)
            compose.waitForIdle()
        }
        fun go(how: InboxViewModel.() -> Unit) {
            model.how()
            compose.waitForIdle()
        }
        scroll(60)
        mail("Mail 61,").assertIsDisplayed()
        go { open(own) }
        mail("Messe 1,").assertIsDisplayed()
        scroll(30)
        go { openInbox() }
        mail("Mail 61,").assertIsDisplayed()
        go { setFilter(MailFilter.UNREAD) }
        mail("Mail 1,").assertIsDisplayed()
        go { setFilter(MailFilter.ALL) }
        mail("Mail 61,").assertIsDisplayed()
        go { open(own) }
        mail("Messe 31,").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun backFromTheMailToTheListToTheInboxAndOut() {
        mailbox()
        seed { mail(folder("a", role = FolderRole.SENT, path = "Sent"), "Zusage") }
        show()
        openMenu()
        label("Alle Gesendet").tap()
        mail("Zusage").tap()
        title("Zusage").assertIsDisplayed()
        back()
        title("Gesendet").assertIsDisplayed()
        back()
        title("Alle Posteingänge").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { assertEquals(false, it.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun anotherFolderClosesTheMail() {
        mailbox()
        show()
        mail("Hallenzeiten").tap()
        openMenu()
        label("Alle Gesendet").tap()
        text("Keine Mail geöffnet").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun withoutAccountsTheListLeadsToThem() {
        show()
        button("Konto hinzufügen").tap()
        assertEquals(listOf("openAccounts"), host.calls)
    }
}
