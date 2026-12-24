package com.prudii.mail.inbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val UNDO = "Rückgängig"

@Config(qualifiers = PHONE)
class SwipeTest : LayoutTest() {
    private var plan = 0L
    private var hall = 0L

    /** "Privat" has neither an archive nor a trash. */
    private fun mailbox() = seed {
        val folders = twoAccounts()
        hall = mail(folders.getValue("a"), "Hallenzeiten")
        plan = mail(folders.getValue("b"), "Kursplan", text = "Anbei der Plan")
        mail(folders.getValue("b"), "Raumplan")
        mail(folders.getValue("b-archive"), "Altes")
        mail(folders.getValue("b-trash"), "Abfall")
    }

    private fun ops(id: Long) = runBlocking { box.ops(id) }
    private fun folder(role: FolderRole) {
        model.open(MailScope.AllOf(role))
        compose.waitForIdle()
    }

    @Test
    fun rightArchivesAndUndoBringsTheMailBack() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        mail("Kursplan").assertDoesNotExist()
        assertEquals(listOf(OpType.MOVE to null), ops(plan))
        text("Nachricht archiviert").assertIsDisplayed()
        button(UNDO).tap()
        mail("Kursplan").assertIsDisplayed()
        assertEquals(8.dp, mail("Kursplan").getUnclippedBoundsInRoot().left)
        text("Nachricht archiviert").assertDoesNotExist()
        assertEquals(emptyList<Any>(), ops(plan))
    }

    @Test
    fun leftTrashes() {
        mailbox()
        show()
        swipe("Kursplan", right = false)
        mail("Kursplan").assertDoesNotExist()
        text("Nachricht in den Papierkorb verschoben").assertIsDisplayed()
        folder(FolderRole.INBOX)
        seed { arrived(plan) }
        button(UNDO).tap()
        text("Schon auf dem Server. Du findest die Mail im Papierkorb.").assertIsDisplayed()
        button(UNDO).assertDoesNotExist()
        mail("Kursplan").assertDoesNotExist()
    }

    @Test
    fun undoTooLateNamesTheArchive() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        seed { arrived(plan) }
        button(UNDO).tap()
        text("Schon auf dem Server. Du findest die Mail im Archiv.").assertIsDisplayed()
    }

    @Test
    fun undoWithoutAnAnswerFromTheServerNamesNoPlace() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        seed { sent(plan) }
        button(UNDO).tap()
        text("Zu spät zum Zurückholen. Die Bestätigung vom Server fehlt noch.").assertIsDisplayed()
        mail("Kursplan").assertDoesNotExist()
        assertEquals(listOf(OpType.MOVE to null), ops(plan))
    }

    @Test
    fun aSwipedRowStaysAwayUntilItIsTakenBack() {
        val undone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val archive = Swipe(PrudiiIcons.Archive, "Archivieren", Color.White, Color.Black) { CompletableDeferred(true) }
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme { SwipeRow(archive, null, undone) { Box(Modifier.fillMaxWidth().height(80.dp).testTag("row")) } }
            }
        }
        val row = compose.onNodeWithTag("row")
        row.performTouchInput { swipeRight() }
        compose.mainClock.advanceTimeBy(20_000)
        compose.waitForIdle()
        assertTrue(row.getUnclippedBoundsInRoot().left > 0.dp)
        undone.tryEmit(Unit)
        compose.waitForIdle()
        assertEquals(0.dp, row.getUnclippedBoundsInRoot().left)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = UPRIGHT)
    fun theOpenMailStandsOffFromTheGroundBehindIt() {
        mailbox()
        show()
        mail("Kursplan").tap()
        mail("Kursplan").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(12f, 0f)) }
        }
        compose.waitForIdle()
        val row = mail("Kursplan").getUnclippedBoundsInRoot()
        assertTrue("swiped", row.left > 40.dp)
        val seen = compose.onRoot().captureToImage().toPixelMap()
        // One dp is one pixel. Near the lower edge there is neither picture nor word, and the round corner is over.
        val (left, y) = row.left.value.toInt() to row.bottom.value.toInt() - 12
        assertEquals("the ground behind has the colour of the open mail", seen[left + 20, y], seen[left - 14, y])
        val background = seen[4, mail("Raumplan").getUnclippedBoundsInRoot().bottom.value.toInt() - 12]
        assertEquals("the background lies between them", background, seen[left - 4, y])
        assertNotEquals(seen[left - 14, y], seen[left - 4, y])
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRestingRowHasNoGroundOfItsOwn() {
        val archive = Swipe(PrudiiIcons.Archive, "Archivieren", Color.White, Color.Black) { null }
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    Box(Modifier.background(Color.Red)) {
                        SwipeRow(archive, null, MutableSharedFlow()) { Box(Modifier.fillMaxWidth().height(80.dp).testTag("row")) }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(Color.Red, compose.onNodeWithTag("row").captureToImage().toPixelMap()[200, 40])
    }

    @Test
    fun anArchivedGmailMailLiesInAllMail() {
        seed {
            account("g", "Google", AccountKind.GMAIL)
            folder("g", role = FolderRole.ALL, path = "All")
            plan = mail(folder("g"), "Kursplan")
        }
        show()
        swipe("Kursplan", right = true)
        seed { arrived(plan) }
        button(UNDO).tap()
        text("Schon auf dem Server. Du findest die Mail unter „Alle Mails“.").assertIsDisplayed()
    }

    @Test
    fun aSecondSwipeLeavesTheFirstActionAlone() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        swipe("Raumplan", right = false)
        text("Nachricht archiviert").assertDoesNotExist()
        text("Nachricht in den Papierkorb verschoben").assertIsDisplayed()
        button(UNDO).tap()
        mail("Raumplan").assertIsDisplayed()
        mail("Kursplan").assertDoesNotExist()
        assertEquals(listOf(OpType.MOVE to null), ops(plan))
    }

    @Test
    fun theOfferStaysAsLongAsUndoIsPossible() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        compose.mainClock.advanceTimeBy(3_500)
        button(UNDO).assertIsDisplayed()
        turn("w800dp-h400dp-land")
        button(UNDO).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitForIdle()
        button(UNDO).assertDoesNotExist()
        assertEquals(listOf(OpType.MOVE to null), ops(plan))
    }

    @Test
    fun withoutAnArchiveTheRowComesBack() {
        mailbox()
        show()
        swipe("Hallenzeiten", right = true)
        text("Dieses Konto hat keinen Archivordner.").assertIsDisplayed()
        button(UNDO).assertDoesNotExist()
        assertEquals(8.dp, mail("Hallenzeiten").getUnclippedBoundsInRoot().left)
        assertEquals(emptyList<Any>(), ops(hall))
        swipe("Hallenzeiten", right = false)
        text("Dieses Konto hat keinen Papierkorb.").assertIsDisplayed()
        mail("Hallenzeiten").assertIsDisplayed()
    }

    @Test
    fun aShortSwipeNamesTheActionAndDoesNothing() {
        mailbox()
        show()
        mail("Kursplan").performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(10f, 0f)) }
        }
        text("Archivieren").assertIsDisplayed()
        mail("Kursplan").performTouchInput {
            // Quick, but not far.
            moveBy(Offset(10f, 0f), 1)
            up()
        }
        compose.waitForIdle()
        assertEquals(8.dp, mail("Kursplan").getUnclippedBoundsInRoot().left)
        text("Archivieren").assertDoesNotExist()
        assertEquals(emptyList<Any>(), ops(plan))
    }

    @Test
    fun scrollingUpAndDownIsNoSwipe() {
        mailbox()
        show()
        mail("Kursplan").performTouchInput {
            down(center)
            // Mostly upwards, but sideways enough for a swipe.
            moveBy(Offset(60f, -100f))
            moveBy(Offset(200f, 0f))
            up()
        }
        compose.waitForIdle()
        mail("Kursplan").assertIsDisplayed()
        assertEquals(emptyList<Any>(), ops(plan))
    }

    @Test
    fun inTheArchiveNothingIsArchived() {
        mailbox()
        show()
        folder(FolderRole.ARCHIVE)
        assertEquals(listOf("Löschen", "Mit Stern markieren", "Als gelesen markieren"), spokenActions("Altes").map { it.label })
        swipe("Altes", right = true)
        mail("Altes").assertIsDisplayed()
        text("Nachricht archiviert").assertDoesNotExist()
    }

    @Test
    fun inTheTrashDeletingAsksFirst() {
        mailbox()
        show()
        folder(FolderRole.TRASH)
        swipe("Abfall", right = false)
        val question = "Die E-Mail wird auch auf dem Server gelöscht. Danach lässt sie sich nicht wiederherstellen."
        text(question).assertIsDisplayed()
        mail("Abfall").assertExists()
        button("Abbrechen").tap()
        text(question).assertDoesNotExist()
        mail("Abfall").assertIsDisplayed()
        assertEquals(8.dp, mail("Abfall").getUnclippedBoundsInRoot().left)
        speak("Abfall", "Endgültig löschen")
        button("Endgültig löschen").tap()
        mail("Abfall").assertDoesNotExist()
        text("Nachricht endgültig gelöscht").assertIsDisplayed()
        button(UNDO).tap()
        mail("Abfall").assertIsDisplayed()
    }

    @Test
    fun everythingWorksWithTalkBackToo() {
        mailbox()
        show()
        assertEquals(
            listOf("Archivieren", "Löschen", "Mit Stern markieren", "Als gelesen markieren"), spokenActions("Kursplan").map { it.label },
        )
        speak("Kursplan", "Mit Stern markieren")
        speak("Kursplan", "Als gelesen markieren")
        assertEquals(setOf(OpType.STAR to true, OpType.READ to true), ops(plan).toSet())
        speak("Kursplan", "Stern entfernen")
        speak("Kursplan", "Als ungelesen markieren")
        assertEquals(setOf(OpType.STAR to false, OpType.READ to false), ops(plan).toSet())
        assertEquals("Auswählen", mail("Kursplan").fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        speak("Kursplan", "Löschen")
        mail("Kursplan").assertDoesNotExist()
        speak("Raumplan", "Archivieren")
        text("Nachricht archiviert").assertIsDisplayed()
    }

    @Test
    fun theMenuIsNotPulledInByASwipe() {
        mailbox()
        show()
        swipe("Kursplan", right = true)
        text("Konten und Abruf").assertIsNotDisplayed()
        assertTrue(ops(plan).isNotEmpty())
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w400dp-h800dp-port")
    fun theSidesFollowTheReadingDirection() {
        mailbox()
        show()
        swipe("Kursplan", right = false)
        text("Message archived").assertIsDisplayed()
        swipe("Raumplan", right = true)
        text("Message moved to the trash").assertIsDisplayed()
    }

    @Test
    fun aTapStillOpensTheMail() {
        mailbox()
        show()
        mail("Kursplan").performTouchInput { click() }
        compose.waitForIdle()
        text("Anbei der Plan").assertIsDisplayed()
    }
}
