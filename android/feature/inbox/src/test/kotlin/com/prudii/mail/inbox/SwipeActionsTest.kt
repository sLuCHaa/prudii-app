package com.prudii.mail.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.data.SwipeSides
import com.prudii.mail.data.db.OpType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** What the settings choose for the two sides of a swipe is what the rows do, and what TalkBack offers. */
@Config(qualifiers = PHONE)
class SwipeActionsTest : LayoutTest() {
    private var plan = 0L

    private fun mailbox(sides: SwipeSides) {
        host.change { it.copy(swipe = sides) }
        seed {
            val folders = twoAccounts()
            plan = mail(folders.getValue("b"), "Kursplan")
            mail(folders.getValue("b"), "Raumplan")
        }
        show()
    }

    private fun ops(id: Long) = runBlocking { box.ops(id) }

    @Test
    fun swipeActions() {
        mailbox(SwipeSides(right = SwipeAction.DELETE, left = SwipeAction.ARCHIVE))
        swipe("Kursplan", right = true)
        mail("Kursplan").assertDoesNotExist()
        text("Nachricht in den Papierkorb verschoben").assertIsDisplayed()
        swipe("Raumplan", right = false)
        mail("Raumplan").assertDoesNotExist()
        text("Nachricht archiviert").assertIsDisplayed()
    }

    @Test
    fun markReadComesStraightBack() {
        mailbox(SwipeSides(right = SwipeAction.MARK_READ, left = SwipeAction.MARK_READ))
        swipe("Kursplan", right = true)
        mail("Kursplan").assertIsDisplayed()
        assertEquals(8.dp, mail("Kursplan").getUnclippedBoundsInRoot().left)
        assertTrue("the mail was marked", ops(plan).any { it.first == OpType.READ })
        swipe("Raumplan", right = false)
        mail("Raumplan").assertIsDisplayed()
    }

    @Test
    fun nothingCannotBeSwiped() {
        mailbox(SwipeSides(right = SwipeAction.NOTHING, left = SwipeAction.NOTHING))
        swipe("Kursplan", right = true)
        // The first swipe pulled the menu in, and the list made room for it: its edge is outside of the window.
        mail("Kursplan").performTouchInput { swipeLeft(startX = right - 60.dp.toPx()) }
        compose.waitForIdle()
        mail("Kursplan").assertIsDisplayed()
        assertEquals(8.dp, mail("Kursplan").getUnclippedBoundsInRoot().left)
        assertEquals(emptyList<Any>(), ops(plan))
        assertTrue(spokenActions("Kursplan").none { it.label == "Archivieren" })
    }

    @Test
    fun talkBackFollowsTheSwipes() {
        mailbox(SwipeSides(right = SwipeAction.MARK_READ, left = SwipeAction.ARCHIVE))
        val labels = spokenActions("Kursplan").map { it.label }
        assertEquals(1, labels.count { it == "Als gelesen markieren" })
        assertTrue("Archivieren" in labels)
        assertTrue(labels.none { it.startsWith("Löschen") || it.startsWith("In den Papierkorb") })
    }
}
