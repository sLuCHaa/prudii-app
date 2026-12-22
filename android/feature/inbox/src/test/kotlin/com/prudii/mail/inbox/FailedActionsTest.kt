package com.prudii.mail.inbox

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "de-w400dp-h1400dp-port")
class FailedActionsTest : LayoutTest() {
    private lateinit var inbox: FolderEntity
    private lateinit var archive: FolderEntity
    private lateinit var own: FolderEntity

    private fun mailbox(block: suspend TestMailbox.() -> Unit) = seed {
        account("a", "Arbeit")
        inbox = folder("a")
        archive = folder("a", role = FolderRole.ARCHIVE, path = "Archive")
        own = folder("a", role = FolderRole.CUSTOM, path = "Messe 2027")
        block()
    }

    private fun openSheet() {
        show()
        button("Ansehen").tap()
    }

    @Test
    fun theBannerOpensTheList() {
        mailbox {
            failedOp("a", mail(inbox, "Kursplan"), OpType.MOVE, target = archive)
            failedOp("a", mail(inbox, "Raumplan"), reason = OpReason.NOT_FOUND)
        }
        show()
        text("2 Aktionen haben nicht geklappt").assertIsDisplayed()
        button("Ansehen").tap()
        text("Das hat nicht geklappt").assertIsDisplayed()
        text("Kursplan").assertIsDisplayed()
        text("Geplant: Archivieren").assertIsDisplayed()
        text("Der Server hat das abgelehnt.").assertIsDisplayed()
        text("Raumplan").assertIsDisplayed()
        text("Geplant: Als gelesen markieren").assertIsDisplayed()
        text("Die Mail oder der Zielordner wurde auf dem Server nicht gefunden.").assertIsDisplayed()
        compose.onAllNodes(hasText("Arbeit") and hasAnyAncestor(isDialog())).assertCountEquals(2)
        turn("w1280dp-h800dp-land")
        text("Das hat nicht geklappt").assertIsDisplayed()
    }

    @Test
    fun discardingSaysFirstWhatThenHolds() {
        mailbox { failedOp("a", mail(inbox, "Kursplan"), OpType.MOVE, target = archive) }
        openSheet()
        mail("Kursplan").assertDoesNotExist()
        button("Verwerfen").tap()
        text("Die Mail liegt dann wieder im Posteingang.").assertIsDisplayed()
        button("Abbrechen").tap()
        text("Geplant: Archivieren").assertIsDisplayed()
        button("Verwerfen").tap()
        compose.onAllNodes(hasText("Verwerfen") and hasClickAction())[1].tap()
        text("Das hat nicht geklappt").assertDoesNotExist()
        button("Ansehen").assertDoesNotExist()
        mail("Kursplan").assertIsDisplayed()
    }

    @Test
    fun tryingAgain() {
        var id = 0L
        mailbox {
            val mail = mail(inbox, "Kursplan")
            id = failedOp("a", mail, OpType.STAR)
        }
        openSheet()
        text("Geplant: Mit Stern markieren").assertIsDisplayed()
        button("Nochmal").tap()
        assertEquals(OpState.WAITING, runBlocking { db.pendingOpDao().byId(id)!!.state })
        text("Das hat nicht geklappt").assertDoesNotExist()
    }

    private fun afterwards(expected: String, op: suspend TestMailbox.() -> Unit) {
        mailbox(op)
        openSheet()
        button("Verwerfen").tap()
        text(expected).assertIsDisplayed()
    }

    @Test
    fun readAgain() = afterwards("Die Mail gilt dann wieder als gelesen.") { failedOp("a", mail(inbox, "x", read = true), value = false) }

    @Test
    fun unreadAgain() = afterwards("Die Mail gilt dann wieder als ungelesen.") { failedOp("a", mail(inbox, "x")) }

    @Test
    fun withoutStarAgain() = afterwards("Die Mail hat dann keinen Stern.") { failedOp("a", mail(inbox, "x"), OpType.STAR) }

    @Test
    fun withStarAgain() = afterwards("Die Mail hat dann wieder ihren Stern.") {
        failedOp("a", mail(inbox, "x", starred = true), OpType.STAR, value = false)
    }

    @Test
    fun backInItsFolder() = afterwards(
        "Die Mail liegt dann wieder im Ordner „Messe 2027“. Ob sie auf dem Server noch dort ist, ist nicht sicher.",
    ) { failedOp("a", mail(own, "x"), OpType.MOVE, target = archive, reason = OpReason.NOT_FOUND) }

    @Test
    fun theMailItselfIsGone() {
        afterwards("Die Mail ist auf diesem Gerät nicht mehr da. Verwerfen entfernt nur diesen Hinweis.") {
            val mail = mail(inbox, "x")
            failedOp("a", mail, OpType.MOVE)
            remove(mail)
        }
        button("Abbrechen").tap()
        text("Diese E-Mail ist nicht mehr verfügbar").assertIsDisplayed()
        text("Geplant: Verschieben").assertIsDisplayed()
        button("Nochmal").assertDoesNotExist()
    }

    @Test
    fun whatWasPlanned() {
        mailbox {
            failedOp("a", mail(inbox, "1"), OpType.MOVE, target = own)
            failedOp("a", mail(inbox, "2"), OpType.MOVE, target = folder("a", role = FolderRole.TRASH, path = "Trash"))
            failedOp("a", mail(inbox, "3"), OpType.DELETE)
            failedOp("a", mail(inbox, "4"), value = false)
            failedOp("a", mail(inbox, "5"), OpType.STAR, value = false)
        }
        openSheet()
        for (plan in listOf(
            "In „Messe 2027“ verschieben", "In den Papierkorb verschieben", "Endgültig löschen", "Als ungelesen markieren", "Stern entfernen",
        )) text("Geplant: $plan").assertIsDisplayed()
    }
}
