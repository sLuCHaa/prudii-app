package com.prudii.mail.inbox

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

private const val UNDO = "Rückgängig"
private const val INBOX_ONLY = "POP3 lädt nur den Posteingang. Gesendete Mails und andere Ordner bleiben auf dem Server."

/** IMAP, Outlook and POP3 side by side: texts and menus follow the kind of the account. */
@Config(qualifiers = PHONE)
class LocalOnlyTest : LayoutTest() {
    private val ids = mutableMapOf<String, Long>()
    private val inboxes = mutableMapOf<String, FolderEntity>()

    private fun threeKinds(withArchive: Boolean = true, pop3Rule: Boolean = false) {
        seed {
            account("a", "Arbeit")
            account("o", "Verein", AccountKind.OUTLOOK)
            account("p", "Privat", AccountKind.POP3)
            for (id in listOf("a", "o", "p")) {
                inboxes[id] = folder(id)
                folder(id, role = FolderRole.TRASH, path = "Trash")
                if (withArchive || id == "p") folder(id, role = FolderRole.ARCHIVE, path = "Archive")
            }
            for ((id, name) in mapOf("a" to "Plan-A", "o" to "Plan-O", "p" to "Plan-P")) {
                ids[id] = mail(inboxes.getValue(id), name)
            }
        }
        host.change { it.copy(localOnly = setOf("p"), serverDelete = if (pop3Rule) setOf("p") else emptySet()) }
    }

    private fun deleteQuestion(vararg accounts: String) {
        show()
        model.remove(accounts.map { ids.getValue(it) }.toSet(), inTrash = true)
        compose.waitForIdle()
    }

    @Test
    fun deleteTexts() {
        threeKinds()
        deleteQuestion("a")
        text("Die E-Mail wird auch auf dem Server gelöscht. Danach lässt sie sich nicht wiederherstellen.").assertIsDisplayed()
        button("Abbrechen").tap()
        model.remove(setOf(ids.getValue("o")), inTrash = true)
        compose.waitForIdle()
        text("Die E-Mail wird auch auf dem Server gelöscht. Danach lässt sie sich nicht wiederherstellen.").assertIsDisplayed()
        button("Abbrechen").tap()
        model.remove(setOf(ids.getValue("p")), inTrash = true)
        compose.waitForIdle()
        text("Die E-Mail wird nur auf diesem Gerät gelöscht. Danach lässt sie sich nicht wiederherstellen.").assertIsDisplayed()
        button("Abbrechen").tap()
        model.remove(setOf(ids.getValue("a"), ids.getValue("p")), inTrash = true)
        compose.waitForIdle()
        compose.onNode(hasText("nur auf diesem Gerät", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("auch auf dem Server", substring = true)).assertIsDisplayed()
    }

    @Test
    fun deleteTextWithTheSwitchNamesTheServer() {
        threeKinds(pop3Rule = true)
        deleteQuestion("p")
        text("Die E-Mail wird auf diesem Gerät und auch auf dem Server gelöscht. Danach lässt sie sich nicht wiederherstellen.")
            .assertIsDisplayed()
    }

    @Test
    fun pop3InboxOnlyHint() {
        threeKinds()
        show()
        openMenu()
        label("Privat").tap()
        text(INBOX_ONLY).assertIsDisplayed()
        label("Arbeit").tap()
        text(INBOX_ONLY).assertDoesNotExist()
        label("Verein").tap()
        text(INBOX_ONLY).assertDoesNotExist()
    }

    @Test
    fun noArchiveFolder() {
        threeKinds(withArchive = false)
        show()
        swipe("Plan-O", right = true)
        text("Dieses Konto hat keinen Archivordner.").assertIsDisplayed()
        mail("Plan-O").assertIsDisplayed()
        assertEquals(emptyList<Any>(), seedOps("o"))
    }

    private fun seedOps(account: String): List<Pair<OpType, Boolean?>> =
        kotlinx.coroutines.runBlocking { box.ops(ids.getValue(account)) }

    @Test
    fun pendingTextsOfPop3NameNoServer() {
        threeKinds()
        show()
        swipe("Plan-P", right = true)
        text("Nachricht archiviert").assertIsDisplayed()
        seed { arrived(ids.getValue("p")) }
        button(UNDO).tap()
        text("Schon erledigt. Du findest die Mail im Archiv.").assertIsDisplayed()
        compose.onAllNodes(hasText("Server", substring = true)).assertCountEquals(0)
    }

    @Test
    fun pendingTextsOfImapStillNameTheServer() {
        threeKinds()
        show()
        swipe("Plan-A", right = true)
        seed { arrived(ids.getValue("a")) }
        button(UNDO).tap()
        text("Schon auf dem Server. Du findest die Mail im Archiv.").assertIsDisplayed()
    }

    @Test
    fun failedActionsOfPop3NameNoServer() {
        threeKinds()
        seed {
            failedOp("p", ids.getValue("p"), OpType.MOVE, target = null, reason = OpReason.REFUSED)
            failedOp("p", mail(inboxes.getValue("p"), "Zwei"), reason = OpReason.NOT_FOUND)
        }
        show()
        button("Ansehen").tap()
        text("Das ging nicht.").assertIsDisplayed()
        text("Die Mail oder der Zielordner wurde nicht gefunden.").assertIsDisplayed()
        compose.onAllNodes(hasText("Server", substring = true)).assertCountEquals(0)
    }
}
