package com.prudii.mail.inbox

import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(qualifiers = PHONE)
class FolderDrawerTest : LayoutTest() {
    private lateinit var ids: Map<String, com.prudii.mail.data.db.FolderEntity>

    private fun assertOrder(vararg labels: String) {
        val tops = labels.map { label(it).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted().distinct(), tops)
    }

    @Test
    fun allShowsMergedFolders() {
        seed {
            val folders = twoAccounts()
            mail(folders.getValue("a"), "Eins")
            mail(folders.getValue("b"), "Zwei")
            mail(folders.getValue("b"), "Drei", read = true)
        }
        show()
        openMenu()
        assertOrder(
            "Alle Posteingänge, 2 ungelesen", "Markiert", "Alle Gesendet", "Alle Entwürfe", "Alle Archiv", "Alle Spam", "Alle Papierkorb",
        )
        label("Alle Posteingänge, 2 ungelesen").assertIsSelected()
        assertFalse(isTab("Alle Posteingänge, 2 ungelesen"))
        assertTrue("the accounts are", isTab("Arbeit"))
        label("Messe 2027").assertDoesNotExist()
    }

    @Test
    fun anAccountChangesTheFoldersAndTheDrawerStays() {
        seed { ids = twoAccounts() }
        show()
        openMenu()
        label("Arbeit").tap()
        label("Arbeit").assertIsDisplayed().assertIsSelected()
        assertOrder("Alle Posteingänge", "Markiert", "Posteingang", "Gesendet", "Entwürfe", "Archiv", "Spam", "Papierkorb", "Messe 2027")
        assertEquals(MailScope.Folder(ids.getValue("b").id), model.state.value!!.scope)
        label("Alle Konten").tap()
        label("Alle Gesendet").assertIsDisplayed()
        assertEquals(MailScope.AllOf(FolderRole.INBOX), model.state.value!!.scope)
    }

    @Test
    fun starred_and_all_inboxes_first() {
        seed { twoAccounts() }
        show()
        openMenu()
        label("Arbeit").tap()
        assertOrder("Alle Posteingänge", "Markiert", "Posteingang", "Gesendet")
        label("Alle Posteingänge").assertIsDisplayed()
        label("Posteingang").assertIsSelected()
    }

    @Test
    fun outboxAndDraftsShowOnlyWhenSomethingIsIn() {
        seed { twoAccounts() }
        show()
        openMenu()
        label("Postausgang (3)").assertDoesNotExist()
        label("Entwürfe auf diesem Gerät (2)").assertDoesNotExist()
        host.change { it.copy(outbox = 3, drafts = 2) }
        compose.waitForIdle()
        label("Postausgang (3)").assertIsDisplayed().assertHeightIsAtLeast(48.dp).tap()
        assertEquals(listOf("openOutbox"), host.calls)
        openMenu()
        label("Entwürfe auf diesem Gerät (2)").assertIsDisplayed().tap()
        assertEquals(listOf("openOutbox", "openDrafts"), host.calls)
        openMenu()
        host.change { it.copy(outbox = 0, drafts = 0) }
        compose.waitForIdle()
        label("Postausgang (3)").assertDoesNotExist()
        label("Entwürfe auf diesem Gerät (2)").assertDoesNotExist()
    }

    @Test
    fun settings_entry_opens_settings() {
        seed { twoAccounts() }
        show()
        openMenu()
        button("Einstellungen").assertHeightIsAtLeast(48.dp).tap()
        assertEquals(listOf("openSettings"), host.calls)
        // The accounts keep their own entry.
        openMenu()
        button("Konten und Abruf").tap()
        assertEquals(listOf("openSettings", "openAccounts"), host.calls)
    }

    @Test
    fun aFolderIsFetchedAndTheDrawerCloses() {
        lateinit var own: MailScope.Folder
        var inbox = 0L
        seed { twoAccounts().also { own = MailScope.Folder(it.getValue("b-own").id); inbox = it.getValue("b").id } }
        show()
        openMenu()
        label("Arbeit").tap()
        label("Messe 2027").tap()
        label("Messe 2027").assertIsNotDisplayed()
        title("Messe 2027").assertIsDisplayed()
        assertEquals(own, model.state.value!!.scope)
        assertEquals(listOf("openFolder $inbox", "openFolder ${own.id}"), host.calls)
        text("Dieser Ordner ist leer").assertIsDisplayed()
    }

    @Test
    fun emptyTrashAndNoSpam() {
        seed { twoAccounts() }
        show()
        openMenu()
        label("Alle Papierkorb").tap()
        text("Papierkorb ist leer").assertIsDisplayed()
        openMenu()
        label("Alle Spam").tap()
        text("Kein Spam").assertIsDisplayed()
    }

    @Test
    fun theWayToTheAccounts() {
        seed { twoAccounts() }
        show()
        openMenu()
        button("Konten und Abruf").tap()
        assertEquals(listOf("openAccounts"), host.calls)
        button("Konten und Abruf").assertIsNotDisplayed()
    }

    @Test
    fun withoutAccounts() {
        show()
        openMenu()
        button("Konten und Abruf").tap()
        assertEquals(listOf("openAccounts"), host.calls)
        label("Alle Konten").assertDoesNotExist()
    }

    @Test
    fun oneAccountNeedsNoChoice() {
        seed {
            account("a", "Privat")
            folder("a")
            folder("a", role = FolderRole.CUSTOM, path = "Messe 2027")
        }
        show()
        openMenu()
        label("Alle Konten").assertDoesNotExist()
        label("Posteingang").assertIsSelected()
        label("Messe 2027").assertIsDisplayed()
        text("14:32 synchronisiert").assertIsDisplayed()
    }

    @Test
    fun backClosesTheDrawerFirst() {
        seed { twoAccounts() }
        show()
        openMenu()
        label("Alle Gesendet").tap()
        openMenu()
        back()
        label("Alle Gesendet").assertIsNotDisplayed()
        title("Gesendet").assertIsDisplayed()
    }

    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun entries_are_clickable_while_moving() {
        seed { twoAccounts() }
        show()
        compose.mainClock.autoAdvance = false
        label("Menü").performClick()
        frames(3)
        // The drawer is on its way and the entry has not come in yet; it still takes the tap.
        label("Markiert").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(MailScope.Starred(null), model.state.value!!.scope)
        label("Markiert").assertIsNotDisplayed()
    }

    @Test
    fun a_chosen_entry_is_clickable_in_a_drawer_without_motion() {
        Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        seed { twoAccounts() }
        show()
        compose.mainClock.autoAdvance = false
        label("Menü").performClick()
        frames(3)
        label("Markiert").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(MailScope.Starred(null), model.state.value!!.scope)
    }
}
