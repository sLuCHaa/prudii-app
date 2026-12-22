package com.prudii.mail.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarTest {
    private data class Case(val name: String, val address: String, val from: Long, val to: Long, val initials: String)

    // Computed with src/lib/gradientFromEmail.ts.
    private val cases = listOf(
        Case("Mara Klein", "mara.klein@example.org", 0x06b6d4, 0x3b82f6, "MK"),
        Case("Jonas", "jonas@example.org", 0xf43f5e, 0xf97316, "J"),
        Case("  lena   maria  vogt ", "Lena.Vogt@Example.org", 0xd946ef, 0xec4899, "LV"),
        Case("", "newsletter@example.org", 0x14b8a6, 0x22c55e, "N"),
        Case("   ", "buchhaltung@example.org", 0x0ea5e9, 0x6366f1, "B"),
        Case("Émile Öztürk", "emile@example.org", 0x10b981, 0x06b6d4, "ÉÖ"),
        Case("Anna van der Berg", "anna.berg@example.org", 0x06b6d4, 0x3b82f6, "AB"),
        Case("ben o", "office+shop@example.org", 0xf59e0b, 0xef4444, "BO"),
        Case("Иван Петров", "ivan@example.org", 0x10b981, 0x06b6d4, "ИП"),
        Case("", "zoe.with.a.very.long.local.part.for.overflow@example.org", 0xe11d48, 0xf43f5e, "Z"),
    )

    @Test
    fun coloursMatchTheDesktop() = cases.forEach {
        assertEquals(it.address, Color(0xFF000000 or it.from) to Color(0xFF000000 or it.to), avatarColors(it.address))
    }

    @Test
    fun initialsMatchTheDesktop() = cases.forEach {
        assertEquals(it.address, it.initials, initials(it.name, it.address))
    }

    @Test
    fun emojiStaysWhole() {
        assertEquals("🚀T", initials("🚀 Team", "team@example.org"))
        assertEquals("M🌻", initials("Mara 🌻", "mara@example.org"))
        assertEquals("𝔸", initials("𝔸da", "ada@example.org"))
        assertEquals("🎉", initials("", "🎉@example.org"))
    }

    @Test
    fun visibleCharactersStayWhole() {
        val flag = "\uD83C\uDDE9\uD83C\uDDEA"
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val thumb = "\uD83D\uDC4D\uD83C\uDFFD"
        val heart = "\u2764\uFE0F"
        assertEquals(flag + "T", initials("$flag Team", "team@example.org"))
        assertEquals("M$family", initials("Mara $family", "mara@example.org"))
        assertEquals(thumb, initials(thumb + "ok", "ok@example.org"))
        assertEquals(heart, initials(heart, "heart@example.org"))
        // E followed by a combining acute accent.
        assertEquals("E\u0301", initials("e\u0301mile", "emile@example.org"))
    }

    @Test
    fun nothingToShow() = assertEquals("?", initials("", ""))
}
