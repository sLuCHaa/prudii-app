package com.prudii.mail.reader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStringsTest {
    private val dirs = listOf("values", "values-de", "values-es", "values-fr", "values-pt", "values-ru", "values-zh")
    private val codes = listOf(
        "auth_fail", "link_mismatch", "lookalike_domain", "name_brand_mismatch", "name_has_other_address",
        "new_address_on_known_domain", "punycode_domain", "reply_to_differs",
    )

    private fun names(dir: String): Map<String, String> {
        val text = File("src/main/res/$dir").listFiles { f -> f.extension == "xml" }!!.joinToString("\n") { it.readText() }
        return Regex("<string name=\"(\\w+)\">(.*?)</string>").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun everyReason() {
        for (dir in dirs) {
            val s = names(dir)
            for (code in codes) assertTrue("$dir $code", s["scam_reason_$code"]?.isNotBlank() == true)
            for (key in listOf("scam_warning_title", "scam_caution_title", "scam_allow", "scam_move_to_spam")) assertTrue("$dir $key", s[key]?.isNotBlank() == true)
        }
    }

    @Test fun pictureLineIsThereInEveryLanguage() {
        for (dir in dirs) {
            val s = names(dir)
            for (key in listOf("reader_images_failed", "reader_images_missing")) {
                assertTrue("$dir $key", s[key]?.contains("%1\$d") == true)
            }
            assertTrue("$dir reader_retry_images", s["reader_retry_images"]?.isNotBlank() == true)
            for (key in listOf("reader_tracked_held", "reader_show_tracked")) assertTrue("$dir $key", s[key]?.isNotBlank() == true)
        }
    }

    @Test fun everyCodeHasAnId() {
        for (code in codes) assertNotNull(code, reasonRes(code))
    }

    @Test fun unknownReasonHasNoId() = assertNull(reasonRes("from_the_future"))

    @Test fun sameKeysAndPlaceholdersInAllLanguages() {
        val english = names("values")
        for (dir in dirs.drop(1)) {
            val other = names(dir)
            assertEquals(dir, english.keys, other.keys)
            for ((key, value) in english) {
                val a = Regex("%\\d\\$[sd]|\\{\\{\\w+}}").findAll(value).map { it.value }.sorted().toList()
                val b = Regex("%\\d\\$[sd]|\\{\\{\\w+}}").findAll(other.getValue(key)).map { it.value }.sorted().toList()
                assertEquals("$dir $key", a, b)
            }
        }
    }

    @Test fun placeholdersAreFilled() {
        assertEquals("Link zeigt a.test, führt zu b.test", fill("Link zeigt {{shown}}, führt zu {{real}}", mapOf("shown" to "a.test", "real" to "b.test")))
        assertEquals("zu ", fill("zu {{real}}", emptyMap()))
    }

    @Test fun noGermanInEnglish() {
        val words = Regex("\\b(der|die|das|und|nicht|ist|ein|eine|keine|kein|wird|mit|für|oder|wenn|aber|noch|zum|zur|dein|deine|dir|du)\\b")
        for ((key, value) in names("values")) {
            assertTrue("$key: $value", !value.any { it in "äöüßÄÖÜ" } && words.find(value) == null)
        }
    }
}
