package com.prudii.mail.inbox

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = PHONE)
class MailTextScreenTest : LayoutTest() {
    private var id = 0L

    private fun open(text: String, attachment: Boolean = false, subject: String = "Vertragsentwurf") {
        seed {
            account("a", "Arbeit")
            id = mail(
                folder("a"), subject, at("2027-01-15T14:28"), attachment = attachment, text = text, to = "alex@example.org, ida@example.org",
            )
        }
        show()
        mail(subject.ifEmpty { "(Kein Betreff)" }).tap()
    }

    @Test
    fun showsTheWholeMail() {
        open("Hallo Alex,\n\nbis Dienstag.", attachment = true)
        title("Vertragsentwurf").assertIsDisplayed()
        text("Mara Klein").assertIsDisplayed()
        text("An alex@example.org, ida@example.org").assertIsDisplayed()
        text("14:28").assertIsDisplayed()
        text("Hallo Alex,\n\nbis Dienstag.").assertIsDisplayed()
        text("plan.pdf").assertIsDisplayed().assertHasNoClickAction()
        text("Anhänge und Formatierung kommen später.").assertIsDisplayed()
    }

    @Test
    fun linksAndTagsAreOnlyText() {
        val text = "Siehe https://example.org <b>heute</b> &amp; morgen"
        open(text)
        val node = text(text).assertIsDisplayed().assertHasNoClickAction().fetchSemanticsNode()
        assertTrue(node.config.getOrNull(SemanticsProperties.Text)!!.all { it.getLinkAnnotations(0, it.length).isEmpty() })
        assertEquals(null, node.config.getOrNull(SemanticsActions.OnClick))
    }

    @Test
    fun withoutSubject() {
        open("Hallo", subject = "")
        title("(Kein Betreff)").assertIsDisplayed()
    }

    @Test
    fun aDeletedMailLeavesAHint() {
        open("Hallo")
        seed { remove(id) }
        compose.waitForIdle()
        text("Diese E-Mail ist nicht mehr verfügbar").assertIsDisplayed()
        text("Hallo").assertDoesNotExist()
        label("Zurück").tap()
        title("Posteingang").assertIsDisplayed()
    }

    @Test
    fun aLongTextStaysComplete() {
        open((1..20_000).joinToString("\n") { "Zeile $it mit etwas Text" })
        compose.onNodeWithTag(MAIL_TEXT).performScrollToNode(hasText("Zeile 20000 mit", substring = true))
        compose.onNode(hasText("Zeile 20000 mit", substring = true)).assertIsDisplayed()
    }

    @Test
    fun chunksLoseNothing() {
        val lines = (1..500).joinToString("\r\n") { "Zeile $it" }
        assertEquals(lines.replace("\r\n", "\n"), chunks(lines).joinToString("\n"))
        assertTrue(chunks(lines).size > 1)
        val endless = "\uD83D\uDE00".repeat(300_000)
        val parts = chunks("a$endless")
        assertEquals("a$endless", parts.joinToString(""))
        assertTrue(parts.all { it.length <= 4_000 && !it.first().isLowSurrogate() })
        assertEquals(emptyList<String>(), chunks("\n \n"))
        val words = chunks("Wochen ".repeat(10_000) + "Ende\nNeu")
        assertEquals("Wochen ".repeat(10_000) + "Ende\nNeu", words.joinToString(""))
        assertTrue("cut at a space", words.dropLast(1).all { it.length == 2_996 && it.endsWith(' ') })
    }
}
