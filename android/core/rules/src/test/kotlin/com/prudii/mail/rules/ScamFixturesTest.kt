package com.prudii.mail.rules

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the same files as `src-tauri/tests/scam_fixtures.rs`. */
class ScamFixturesTest {
    private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    @Test
    fun everyFixtureMatchesRust() {
        val dir = File(System.getProperty("fixtures.dir"), "scam")
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }
        assertTrue("no fixtures in $dir", files.isNotEmpty())
        for (file in files) {
            val case = JSONObject(file.readText())
            val headers = case.getJSONObject("headers").let { h -> h.keys().asSequence().associateWith { h.getString(it) } }
            val from = case.getString("from_email")
            val mail = ScamMail(case.getString("from_name"), from, strings(case.optJSONArray("reply_to")), headers)
            val allowed = if (case.optBoolean("allowed")) setOf(from.trim().lowercase()) else emptySet()
            val context = ScamContext(
                strings(case.optJSONArray("own_domains")).toSet(),
                strings(case.optJSONArray("known_domains")).toSet(),
                strings(case.optJSONArray("known_addresses")).toSet(),
                allowed,
            )
            val result = ScamCheck.check(mail, context)
            val expect = case.getJSONObject("expect")
            assertEquals("${file.name}: level", expect.getString("level").uppercase(), result.level.name)
            val want = expect.getJSONArray("reasons")
            assertEquals("${file.name}: number of reasons", want.length(), result.reasons.size)
            for (i in 0 until want.length()) {
                val w = want.getJSONObject(i)
                val params = w.getJSONObject("params").let { p -> p.keys().asSequence().associateWith { p.getString(it) } }
                assertEquals("${file.name}: code", w.getString("code"), result.reasons[i].code)
                assertEquals("${file.name}: params of ${w.getString("code")}", params, result.reasons[i].params)
            }
        }
    }

    @Test
    fun headerSignalsFollowRust() {
        val s = HeaderSignals.parse(mapOf("x-mailer" to "Brevo Mailer 3", "precedence" to " BULK ", "Auto-Submitted" to "No"))
        assertEquals("Brevo", s.esp)
        assertTrue(s.precedenceBulk && s.isBulk)
        assertEquals(false, s.autoSubmitted)
        assertTrue(HeaderSignals.parse(mapOf("List-Unsubscribe-Post" to "List-Unsubscribe=One-Click")).oneClick)
        assertEquals(false, HeaderSignals.parse(emptyMap()).isBulk)
    }
}
