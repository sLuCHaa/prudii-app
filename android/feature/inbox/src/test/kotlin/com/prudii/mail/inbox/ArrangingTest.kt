package com.prudii.mail.inbox

import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** The menu is arranged by holding an entry and dragging it. */
@Config(qualifiers = PHONE)
class ArrangingTest : LayoutTest() {
    private fun top(label: String) = label(label).getUnclippedBoundsInRoot().top

    private fun assertOrder(vararg labels: String) = assertEquals(labels.toList(), labels.sortedBy(::top))

    /** Holds the entry and moves the finger by so many rows. The finger stays down. */
    private fun lift(label: String, rows: Float) {
        label(label).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(450)
        compose.waitForIdle()
        if (rows != 0f) label(label).performTouchInput { repeat(8) { moveBy(Offset(0f, rows * 48.dp.toPx() / 8)) } }
        compose.waitForIdle()
    }

    private fun drag(label: String, rows: Float) {
        lift(label, rows)
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun action(label: String, name: String) {
        val found = label(label).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == name }
        compose.runOnUiThread { found.action() }
        compose.waitForIdle()
    }

    private fun open() {
        show()
        openMenu()
    }

    @Test
    fun holdingStartsAndDraggingOrders() {
        seed { twoAccounts() }
        open()
        drag("Alle Papierkorb", -3f)
        assertEquals(1, host.calls.size)
        assertTrue(host.calls.single(), host.calls.single().startsWith("folders SENT, TRASH") || host.calls.single().startsWith("folders SENT, DRAFTS, TRASH"))
        title("Anordnen").assertIsDisplayed()
        label("Alle Papierkorb verschieben").assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        button("Fertig").tap()
        title("Prudii Mail").assertIsDisplayed()
        label("Alle Papierkorb verschieben").assertDoesNotExist()
        assertOrder("Alle Posteingänge", "Markiert", "Alle Papierkorb", "Alle Archiv", "Alle Spam")
        // As usual again.
        label("Alle Papierkorb").tap()
        assertEquals(MailScope.AllOf(FolderRole.TRASH), model.state.value!!.scope)
    }

    @Test
    fun whileArrangingATapOpensNothing() {
        seed { twoAccounts() }
        host.change { it.copy(outbox = 1) }
        open()
        drag("Alle Spam", 0f)
        assertTrue("nothing has moved", host.calls.isEmpty())
        for (label in listOf("Alle Spam", "Alle Posteingänge", "Markiert", "Postausgang (1)")) label(label).assertIsNotEnabled().performTouchInput { click() }
        button("Einstellungen").assertIsNotEnabled().performTouchInput { click() }
        compose.waitForIdle()
        title("Anordnen").assertIsDisplayed()
        assertTrue(host.calls.isEmpty())
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.state.value!!.scope)
        for (label in listOf("Alle Posteingänge", "Markiert", "Postausgang (1)")) label("$label verschieben").assertDoesNotExist()
    }

    @Test
    fun aShortTouchAndAScrollDoNotStart() {
        seed { twoAccounts() }
        open()
        label("Alle Spam").performTouchInput { down(center); moveBy(Offset(0f, -60f)) }
        compose.mainClock.advanceTimeBy(600)
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        title("Prudii Mail").assertIsDisplayed()
    }

    @Test
    fun theAccountsOrderTheListAndTheCircles() {
        seed { twoAccounts() }
        open()
        val circle = { label("Arbeit").getUnclippedBoundsInRoot().left }
        val before = circle()
        compose.onNode(androidx.compose.ui.test.hasText("Arbeit") and androidx.compose.ui.test.hasClickAction()).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(450)
        compose.waitForIdle()
        compose.onRoot().performTouchInput { repeat(8) { moveBy(Offset(0f, -9.dp.toPx())) } }
        compose.waitForIdle()
        assertTrue("the circle goes along under the finger", circle() < before)
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("accounts b, a"), host.calls)
    }

    @Test
    fun ownFoldersOfOneAccount() {
        seed {
            account("a", "Privat")
            folder("a")
            for (name in listOf("Eins", "Zwei", "Drei")) folder("a", role = FolderRole.CUSTOM, path = name)
        }
        open()
        action("Drei", "Anordnen")
        action("Drei verschieben", "Nach oben")
        assertEquals(listOf("own a Eins, Drei, Zwei"), host.calls)
        assertOrder("Eins", "Drei", "Zwei")
        button("Zurücksetzen").assertIsDisplayed()
        action("Drei verschieben", "Nach unten")
        text("Zurücksetzen").assertDoesNotExist()
    }

    @Test
    fun backAndATouchBesideEndIt() {
        seed { twoAccounts() }
        open()
        drag("Alle Spam", 0f)
        back()
        title("Prudii Mail").assertIsDisplayed()
        label("Alle Spam").assertIsDisplayed()
        drag("Alle Spam", 0f)
        compose.onRoot().performTouchInput { click(Offset(width - 10f, height / 2f)) }
        compose.waitForIdle()
        title("Prudii Mail").assertIsDisplayed()
        label("Alle Spam").assertIsDisplayed()
        back()
        label("Alle Spam").assertIsNotDisplayed()
    }

    @Test
    fun aSwipeDoesNotCloseWhileArranging() {
        seed { twoAccounts() }
        open()
        drag("Alle Spam", 0f)
        label("Markiert").performTouchInput { down(center); repeat(6) { moveBy(Offset(-40.dp.toPx(), 0f)) }; up() }
        compose.waitForIdle()
        title("Anordnen").assertIsDisplayed()
        label("Alle Spam").assertIsDisplayed()
    }

    @Test
    fun turningTheScreenEndsIt() {
        seed { twoAccounts() }
        open()
        drag("Alle Spam", 0f)
        turn("w800dp-h400dp-land")
        text("Anordnen").assertDoesNotExist()
        turn(PHONE)
        text("Anordnen").assertDoesNotExist()
    }

    @Test
    fun newMailDoesNotDisturbTheFinger() {
        lateinit var spam: com.prudii.mail.data.db.FolderEntity
        seed { spam = twoAccounts().getValue("b-spam") }
        open()
        lift("Alle Papierkorb", -3f)
        seed { mail(spam, "Neu") }
        compose.waitForIdle()
        assertTrue(top("Alle Papierkorb") < top("Alle Spam"))
        assertTrue("not before it is put down", host.calls.isEmpty())
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, host.calls.size)
        assertTrue(top("Alle Papierkorb") < top("Alle Spam"))
    }

    @Test
    fun resetOnlyWhenArranged() {
        seed { twoAccounts() }
        open()
        action("Alle Papierkorb", "Anordnen")
        text("Zurücksetzen").assertDoesNotExist()
        action("Alle Papierkorb verschieben", "Nach oben")
        assertOrder("Alle Papierkorb", "Alle Spam")
        button("Zurücksetzen").tap()
        assertEquals("reset", host.calls.last())
        assertOrder("Alle Spam", "Alle Papierkorb")
        text("Zurücksetzen").assertDoesNotExist()
    }

    @Test
    fun theChosenEntryIsStillChosenAtItsNewPlace() {
        seed { twoAccounts() }
        open()
        label("Alle Spam").tap()
        openMenu()
        drag("Alle Spam", -2f)
        button("Fertig").tap()
        label("Alle Spam").assertIsSelected()
        assertTrue(top("Alle Spam") < top("Alle Archiv"))
    }

    @Test
    fun withoutMotion() {
        Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        seed { twoAccounts() }
        open()
        drag("Alle Papierkorb", -3f)
        button("Fertig").tap()
        assertOrder("Alle Posteingänge", "Alle Papierkorb", "Alle Spam")
        assertFalse(host.calls.isEmpty())
    }

    @Test
    @Config(qualifiers = ACROSS)
    fun theWideMenuIsArrangedTheSameWay() {
        seed { twoAccounts() }
        open()
        drag("Alle Papierkorb", -1f)
        assertEquals(1, host.calls.size)
        back()
        title("Prudii Mail").assertIsDisplayed()
        action("Alle Papierkorb", "Anordnen")
        label("Menü").tap()
        // Folded, and unfolded again as usual.
        label("Menü").tap()
        title("Prudii Mail").assertIsDisplayed()
    }
}
