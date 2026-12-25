package com.prudii.mail.inbox

import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.onAllNodesWithTag
import org.robolectric.Shadows.shadowOf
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

    /** A row alone on the screen; [asks] lets it come straight back, so that it can be pulled again. */
    private fun alone(asks: Boolean = true, haptic: HapticFeedback? = null) {
        val archive = Swipe(PrudiiIcons.Archive, "Archivieren", Color.White, Color.Black, asks) { null }
        compose.activityRule.scenario.onActivity {
            it.setContent {
                val feel = haptic?.let { fake -> LocalHapticFeedback provides fake }
                CompositionLocalProvider(*listOfNotNull(feel).toTypedArray()) {
                    PrudiiTheme { SwipeRow(archive, null, MutableSharedFlow()) { Box(Modifier.fillMaxWidth().height(80.dp).testTag("row")) } }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tag(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true)

    /** The icon behind the row, as it is seen with its size. */
    private fun iconWidth(): Float = tag(SWIPE_ICON).fetchSemanticsNodes().single().let {
        val (from, to) = it.layoutInfo.coordinates.run { localToRoot(Offset.Zero) to localToRoot(Offset(size.width.toFloat(), 0f)) }
        to.x - from.x
    }

    @Test
    @Config(qualifiers = "$PHONE-mdpi")
    fun haptic_fires_once_per_crossing() {
        var ticks = 0
        alone(haptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                if (hapticFeedbackType == HapticFeedbackType.GestureThresholdActivate) ticks++
            }
        })
        // The mark is 35 % of the width, at most 160 dp: 140 dp here.
        fun drag(steps: Int, by: Float) = compose.onNodeWithTag("row").performTouchInput { repeat(steps) { moveBy(Offset(by, 0f)) } }
        compose.onNodeWithTag("row").performTouchInput { down(center) }
        drag(5, 20f)
        assertEquals("not far enough yet", 0, ticks)
        drag(4, 20f)
        assertEquals("the mark is crossed", 1, ticks)
        drag(5, 20f)
        assertEquals("further out is no new crossing", 1, ticks)
        drag(10, -20f)
        assertEquals("coming back is silent", 1, ticks)
        drag(10, 20f)
        assertEquals("a second crossing is a second tick", 2, ticks)
        compose.onNodeWithTag("row").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(2, ticks)
    }

    @Test
    @Config(qualifiers = "$PHONE-mdpi")
    fun the_icon_hops_once_the_row_is_far_enough() {
        alone()
        freeze()
        compose.onNodeWithTag("row").performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(20f, 0f)) }
        }
        frames(3)
        val near = iconWidth()
        compose.onNodeWithTag("row").performTouchInput { repeat(5) { moveBy(Offset(20f, 0f)) } }
        var biggest = 0f
        frames(40) { biggest = maxOf(biggest, iconWidth()) }
        val rest = iconWidth()
        assertTrue("it grows with the way: $near, $rest", rest > near)
        assertTrue("and swings over its end size on the way: $biggest, $rest", biggest > rest + .5f)
        compose.onNodeWithTag("row").performTouchInput { up() }
        settle()
    }

    @Test
    @Config(qualifiers = "$PHONE-mdpi")
    fun a_reduced_row_follows_the_finger_without_a_way_back() {
        Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        alone()
        freeze()
        compose.onNodeWithTag("row").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(20f, 0f)) }
            up()
        }
        // Without time passing, a spring would still be on its way back.
        frames(1)
        assertEquals(0.dp, compose.onNodeWithTag("row").getUnclippedBoundsInRoot().left)
        settle()
    }

    private fun freeze() {
        compose.mainClock.autoAdvance = false
    }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun frames(count: Int, each: () -> Unit = {}) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        each()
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
