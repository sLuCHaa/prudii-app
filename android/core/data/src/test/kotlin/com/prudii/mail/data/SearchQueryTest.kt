package com.prudii.mail.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
    @Test fun wordsAreQuotedAndSearchedAsBeginnings() {
        assertEquals("\"mess*\"", ftsQuery("mess"))
        assertEquals("\"mess*\" \"müller*\"", ftsQuery("  mess   müller "))
    }

    @Test fun nothingToSearchFor() {
        assertNull(ftsQuery(""))
        assertNull(ftsQuery("   \t\n"))
        assertNull(ftsQuery("\" * -"))
    }

    @Test fun specialCharacters() {
        for (input in listOf("\"", "*", "-messe", "OR", "NEAR", "a:b", "(", "\uD83D\uDE00", " ", "x".repeat(5_000), "a\u0000b\u0007c", "\"\"\"x", "NEAR/3 a")) {
            val q = ftsQuery(input)
            if (q != null) {
                assertTrue(q, q.length < 2_000)
                // Every quote inside a word is doubled, so the expression stays one quoted string per word.
                val inner = q.removePrefix("\"").removeSuffix("*\"").split("*\" \"")
                for (w in inner) assertEquals(0, w.replace("\"\"", "").count { it == '"' })
            }
        }
        assertNotNull(ftsQuery("OR"))
        assertEquals("\"OR*\"", ftsQuery("OR"))
        assertEquals("\"\"\"x*\"", ftsQuery("\"x"))
    }

    @Test fun controlCharactersAreSeparators() {
        assertEquals("\"a*\" \"b*\"", ftsQuery("a\u0000b"))
    }

    @Test fun chineseNeedsLike() {
        assertTrue(needsLike("合同"))
        assertTrue(needsLike("abc 合同"))
        assertEquals(false, needsLike("Müller"))
    }

    @Test fun likePatternsEscape() {
        assertEquals(listOf("%50\\%%", "%a\\_b%", "%"), likePatterns("50% a_b"))
    }
}
