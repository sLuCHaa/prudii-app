package com.prudii.mail.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class PlainTextTest {
    @Test fun fixedLinesAreJoined() {
        val text = "Hallo Mia,\n\ndie Fahrkarten liegen bereit und wir treffen uns am Samstag um neun am\nGleis vier. Bring bitte etwas zu essen mit, denn der Zug hat keinen\nSpeisewagen.\n\nViele Grüße\nJona"
        assertEquals(
            "Hallo Mia,\n\ndie Fahrkarten liegen bereit und wir treffen uns am Samstag um neun am Gleis vier. " +
                "Bring bitte etwas zu essen mit, denn der Zug hat keinen Speisewagen.\n\nViele Grüße\nJona",
            blocks(text).single().text,
        )
    }

    @Test fun listsAndShortLinesStay() {
        val text = "Einkauf für das lange Wochenende, bitte bis Freitag alles besorgen und\n- Brot\n- Käse\n1. Butter"
        assertEquals(text, blocks(text).single().text)
        assertEquals("a\nb", unwrap(listOf("a", "b")))
    }

    @Test fun quotesAndSignature() {
        assertEquals(
            listOf(TextBlock(0, "Passt.\n"), TextBlock(1, "Geht Montag?"), TextBlock(2, "Wann?"), TextBlock(0, "Mia", true)),
            blocks("Passt.\n\n> Geht Montag?\n>> Wann?\n-- \nMia"),
        )
    }

    @Test fun addressesAreFound() {
        val text = "Siehe https://example.test/a_(b)?x=1. Oder (www.example.test), sonst info@example.test!"
        assertEquals(
            listOf("https://example.test/a_(b)?x=1", "https://www.example.test", "mailto:info@example.test"),
            addresses(text).map { it.third },
        )
        assertEquals("www.example.test", addresses(text)[1].let { text.substring(it.first, it.second) })
    }
}
