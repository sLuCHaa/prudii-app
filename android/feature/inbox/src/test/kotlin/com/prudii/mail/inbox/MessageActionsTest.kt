package com.prudii.mail.inbox

import androidx.compose.ui.test.assertIsDisplayed
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = PHONE)
class MessageActionsTest : LayoutTest() {
    private var plan = 0L

    private fun open(account: String = "b", folder: String = account) {
        seed {
            val folders = twoAccounts()
            plan = mail(folders.getValue(folder), "Kursplan", text = "Anbei der Plan")
            mail(folders.getValue("b"), "Raumplan")
        }
        show()
        if (folder == "b-trash") model.open(MailScope.AllOf(FolderRole.TRASH))
        if (folder == "b-archive") model.open(MailScope.AllOf(FolderRole.ARCHIVE))
        compose.waitForIdle()
        mail("Kursplan").tap()
    }

    private fun ops() = runBlocking { box.ops(plan) }

    @Test
    fun archivingGoesBackToTheList() {
        open()
        label("Archivieren").tap()
        title("Alle Posteingänge").assertIsDisplayed()
        text("Nachricht archiviert").assertIsDisplayed()
        button("Rückgängig").tap()
        mail("Kursplan").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun nextToTheListNothingIsOpenThen() {
        open()
        label("Löschen").tap()
        text("Keine Mail geöffnet").assertIsDisplayed()
        text("Diese E-Mail ist nicht mehr verfügbar").assertDoesNotExist()
        text("Nachricht in den Papierkorb verschoben").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun aSwipeOfTheOpenMailClosesItToo() {
        open()
        swipe("Kursplan", right = true)
        text("Keine Mail geöffnet").assertIsDisplayed()
        text("Diese E-Mail ist nicht mehr verfügbar").assertDoesNotExist()
    }

    @Test
    fun withoutAnArchiveTheMailStaysOpen() {
        open("a")
        label("Archivieren").tap()
        text("Anbei der Plan").assertIsDisplayed()
        text("Dieses Konto hat keinen Archivordner.").assertIsDisplayed()
    }

    @Test
    fun unreadStaysUnread() {
        open()
        assertEquals(listOf(OpType.READ to true), ops())
        label("Mehr").tap()
        button("Als ungelesen markieren").tap()
        assertEquals(listOf(OpType.READ to false), ops())
        turn(ACROSS)
        text("Anbei der Plan").assertIsDisplayed()
        restart()
        text("Anbei der Plan").assertIsDisplayed()
        assertEquals(listOf(OpType.READ to false), ops())
        label("Mehr").tap()
        button("Als gelesen markieren").tap()
        assertEquals(listOf(OpType.READ to true), ops())
    }

    @Test
    fun starOnAndOff() {
        open()
        label("Mit Stern markieren").tap()
        assertEquals(true, OpType.STAR to true in ops())
        label("Stern entfernen").assertIsDisplayed()
        label("Mehr").tap()
        button("Stern entfernen").tap()
        assertEquals(true, OpType.STAR to false in ops())
    }

    @Test
    fun inTheTrashItAsksFirst() {
        open(folder = "b-trash")
        label("Endgültig löschen").tap()
        button("Abbrechen").tap()
        text("Anbei der Plan").assertIsDisplayed()
        label("Endgültig löschen").tap()
        button("Endgültig löschen").tap()
        title("Papierkorb").assertIsDisplayed()
        text("Nachricht endgültig gelöscht").assertIsDisplayed()
    }

    @Test
    fun inTheArchiveThereIsNoArchiving() {
        open(folder = "b-archive")
        label("Archivieren").assertDoesNotExist()
        label("Löschen").assertIsDisplayed()
    }
}
