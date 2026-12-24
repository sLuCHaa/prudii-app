package com.prudii.mail.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = PHONE)
class SelectionTest : LayoutTest() {
    private val ids = mutableMapOf<String, Long>()

    private fun mailbox() = seed {
        val folders = twoAccounts()
        for (subject in listOf("Eins", "Zwei", "Drei")) ids[subject] = mail(folders.getValue("b"), subject, text = "Text $subject")
        ids["Fremd"] = mail(folders.getValue("a"), "Fremd")
        ids["Abfall"] = mail(folders.getValue("b-trash"), "Abfall")
    }

    private fun ops(subject: String) = runBlocking { box.ops(ids.getValue(subject)) }

    private fun choose(vararg subjects: String) {
        hold(subjects.first())
        subjects.drop(1).forEach { mail(it).tap() }
    }

    private fun more(entry: String) {
        label("Mehr").tap()
        button(entry).tap()
    }

    @Test
    fun aLongPressStartsAndTapsGoOn() {
        mailbox()
        show()
        choose("Eins", "Zwei", "Drei")
        title("3 ausgewählt").assertIsDisplayed()
        title("Alle Posteingänge").assertDoesNotExist()
        button("Ungelesen").assertIsDisplayed()
        mail("Eins").assertIsSelected()
        mail("Fremd").assertIsNotSelected()
        assertEquals(emptyList<String>(), spokenActions("Eins").map { it.label })
        mail("Zwei").tap()
        title("2 ausgewählt").assertIsDisplayed()
        mail("Eins").tap()
        mail("Drei").tap()
        title("Alle Posteingänge").assertIsDisplayed()
    }

    @Test
    fun theMenuHasTheFourEntries() {
        mailbox()
        show()
        choose("Eins", "Zwei")
        label("Mehr").tap()
        for (entry in listOf("Als gelesen markieren", "Als ungelesen markieren", "Mit Stern markieren", "Auswahl aufheben")) {
            button(entry).assertIsDisplayed()
        }
        button("Als gelesen markieren").tap()
        assertEquals(listOf(OpType.READ to true), ops("Eins"))
        title("Alle Posteingänge").assertIsDisplayed()
        choose("Eins", "Drei")
        more("Mit Stern markieren")
        assertEquals(listOf(OpType.STAR to true), ops("Drei"))
        choose("Eins", "Drei")
        more("Stern entfernen")
        assertEquals(listOf(OpType.STAR to false), ops("Drei"))
        choose("Eins", "Drei")
        more("Als ungelesen markieren")
        assertEquals(setOf(OpType.READ to false, OpType.STAR to false), ops("Eins").toSet())
        // It was unread all along.
        assertEquals(listOf(OpType.STAR to false), ops("Drei"))
        choose("Eins")
        more("Auswahl aufheben")
        title("Alle Posteingänge").assertIsDisplayed()
        choose("Eins")
        label("Auswahl aufheben").tap()
        title("Alle Posteingänge").assertIsDisplayed()
    }

    @Test
    fun archivesAllAndTellsWhatCameBack() {
        mailbox()
        show()
        choose("Eins", "Zwei", "Drei")
        label("Archivieren").tap()
        text("3 Nachrichten archiviert").assertIsDisplayed()
        title("Alle Posteingänge").assertIsDisplayed()
        mail("Eins").assertDoesNotExist()
        seed { arrived(ids.getValue("Eins")) }
        button("Rückgängig").tap()
        text("2 von 3 zurückgeholt. Der Rest war schon auf dem Server. Du findest die Mail im Archiv.").assertIsDisplayed()
        mail("Eins").assertDoesNotExist()
        mail("Zwei").assertIsDisplayed()
    }

    @Test
    fun undoOfSeveralWithoutAnAnswer() {
        mailbox()
        show()
        choose("Eins", "Zwei", "Drei")
        label("Archivieren").tap()
        seed { sent(ids.getValue("Eins")) }
        seed { arrived(ids.getValue("Zwei")) }
        button("Rückgängig").tap()
        text("1 von 3 zurückgeholt. Beim Rest war es zu spät, die Bestätigung vom Server fehlt noch.").assertIsDisplayed()
        mail("Drei").assertIsDisplayed()
    }

    @Test
    fun undoOfSeveralTooLate() {
        mailbox()
        show()
        choose("Eins", "Zwei")
        label("Löschen").tap()
        text("2 Nachrichten in den Papierkorb verschoben").assertIsDisplayed()
        seed { listOf("Eins", "Zwei").forEach { arrived(ids.getValue(it)) } }
        button("Rückgängig").tap()
        text("Schon auf dem Server. Du findest die Mails im Papierkorb.").assertIsDisplayed()
    }

    @Test
    fun oneAccountWithoutAnArchiveKeepsEverything() {
        mailbox()
        show()
        choose("Eins", "Fremd")
        label("Archivieren").tap()
        text("Eines der Konten hat keinen Archivordner. Es wurde nichts verschoben.").assertIsDisplayed()
        title("2 ausgewählt").assertIsDisplayed()
        assertEquals(emptyList<Any>(), ops("Eins"))
    }

    @Test
    fun backEndsOnlyTheSelection() {
        mailbox()
        show()
        model.open(MailScope.AllOf(FolderRole.TRASH))
        compose.waitForIdle()
        hold("Abfall")
        back()
        title("Papierkorb").assertIsDisplayed()
        back()
        title("Alle Posteingänge").assertIsDisplayed()
    }

    @Test
    fun survivesTurningAndTheEndOfTheProcess() {
        mailbox()
        show()
        choose("Eins", "Zwei")
        turn(ACROSS)
        title("2 ausgewählt").assertIsDisplayed()
        restart()
        title("2 ausgewählt").assertIsDisplayed()
        mail("Zwei").assertIsSelected()
        label("Archivieren").tap()
        text("2 Nachrichten archiviert").assertIsDisplayed()
    }

    @Test
    fun anotherFilterOrFolderEndsIt() {
        mailbox()
        show()
        choose("Eins")
        button("Ungelesen").tap()
        title("Alle Posteingänge").assertIsDisplayed()
        choose("Eins")
        model.open(MailScope.AllOf(FolderRole.TRASH))
        compose.waitForIdle()
        title("Papierkorb").assertIsDisplayed()
    }

    @Test
    fun aMailThatIsGoneIsNoLongerSelected() {
        mailbox()
        show()
        button("Ungelesen").tap()
        choose("Eins", "Zwei", "Drei")
        seed { remove(ids.getValue("Eins")) }
        compose.waitForIdle()
        title("2 ausgewählt").assertIsDisplayed()
        // Read on another device: the filter no longer shows it.
        seed { markRead(ids.getValue("Zwei")) }
        compose.waitForIdle()
        title("1 ausgewählt").assertIsDisplayed()
        assertEquals(MailFilter.UNREAD, model.state.value!!.filter)
    }

    @Test
    fun inTheTrashItDeletesForeverAfterAsking() {
        mailbox()
        show()
        model.open(MailScope.AllOf(FolderRole.TRASH))
        compose.waitForIdle()
        hold("Abfall")
        label("Endgültig löschen").tap()
        button("Abbrechen").tap()
        title("1 ausgewählt").assertIsDisplayed()
        label("Endgültig löschen").tap()
        button("Endgültig löschen").tap()
        text("Nachricht endgültig gelöscht").assertIsDisplayed()
        title("Papierkorb").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun aTapSelectsAndLeavesTheOpenMail() {
        mailbox()
        show()
        mail("Eins").tap()
        choose("Zwei", "Drei")
        text("Text Eins").assertIsDisplayed()
        mail("Eins").assertIsNotSelected()
        mail("Eins").tap()
        title("3 ausgewählt").assertIsDisplayed()
    }
}
