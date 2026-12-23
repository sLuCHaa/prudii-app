package com.prudii.mail.compose

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StringsTest {
    private val dirs = listOf("values", "values-de", "values-es", "values-fr", "values-pt", "values-ru", "values-zh")

    private fun names(dir: String): Map<String, String> {
        val text = File("src/main/res/$dir").listFiles { f -> f.extension == "xml" }!!.joinToString("\n") { it.readText() }
        return Regex("<string name=\"(\\w+)\">(.*?)</string>").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun sameKeysAndPlaceholdersInAllLanguages() {
        val english = names("values")
        assertTrue(english.isNotEmpty())
        for (dir in dirs.drop(1)) {
            val other = names(dir)
            assertEquals(dir, english.keys, other.keys)
            for ((key, value) in english) {
                val a = Regex("%\\d\\$[sd]").findAll(value).map { it.value }.sorted().toList()
                val b = Regex("%\\d\\$[sd]").findAll(other.getValue(key)).map { it.value }.sorted().toList()
                assertEquals("$dir $key", a, b)
                assertTrue("$dir $key", other.getValue(key).isNotBlank())
            }
        }
    }

    @Test fun noGermanInEnglish() {
        val words = Regex("\\b(der|die|das|und|nicht|ist|ein|eine|keine|kein|wird|mit|für|oder|wenn|aber|noch|zum|zur|dein|deine|dir|du)\\b")
        for ((key, value) in names("values")) {
            assertTrue("$key: $value", !value.any { it in "äöüßÄÖÜ" } && words.find(value) == null)
        }
    }

    @Test fun theMockupWordsAreGerman() {
        val de = names("values-de")
        assertEquals("Von", de["compose_from"])
        assertEquals("An", de["compose_to"])
        assertEquals("Cc Bcc", de["compose_cc_bcc"])
        assertEquals("Betreff", de["compose_subject"])
        assertEquals("Entwurf gespeichert", de["compose_draft_saved"])
        assertEquals("Entwurf konnte nicht gespeichert werden", de["compose_notice_save"])
    }
}
