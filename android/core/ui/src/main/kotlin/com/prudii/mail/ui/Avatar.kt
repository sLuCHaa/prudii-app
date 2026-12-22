package com.prudii.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Initials on the sender's gradient. Silent for screen readers: the name stands next to it. */
@Composable
fun Avatar(name: String, address: String, size: Dp = 40.dp) {
    val (from, to) = avatarColors(address)
    Box(
        Modifier
            .size(size)
            .background(Brush.linearGradient(listOf(from, to)), CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initials(name, address),
            color = Color.White,
            // Converted from dp, so the text keeps fitting the circle at large font sizes.
            fontSize = with(LocalDensity.current) { (size * 0.38f).toSp() },
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

// Pairs, order and hash must stay equal to src/lib/gradientFromEmail.ts.
private val gradients = listOf(
    0xFFF97316 to 0xFFEC4899,
    0xFF8B5CF6 to 0xFF3B82F6,
    0xFF10B981 to 0xFF06B6D4,
    0xFFF43F5E to 0xFFF97316,
    0xFF6366F1 to 0xFF8B5CF6,
    0xFF14B8A6 to 0xFF22C55E,
    0xFFE11D48 to 0xFFF43F5E,
    0xFF0EA5E9 to 0xFF6366F1,
    0xFFD946EF to 0xFFEC4899,
    0xFFF59E0B to 0xFFEF4444,
    0xFF06B6D4 to 0xFF3B82F6,
    0xFF84CC16 to 0xFF10B981,
)

fun avatarColors(address: String): Pair<Color, Color> {
    val hash = address.lowercase().fold(0) { hash, char -> 31 * hash + char.code }
    // As Long: the desktop's Math.abs has no overflow at Int.MIN_VALUE.
    val (from, to) = gradients[(abs(hash.toLong()) % gradients.size).toInt()]
    return Color(from) to Color(to)
}

private val spaces = Regex("[\\s\\p{Z}]+")

fun initials(name: String, address: String): String {
    val words = name.split(spaces).filter { it.isNotEmpty() }
    val letters = when {
        words.size >= 2 -> words.first().firstCharacter() + words.last().firstCharacter()
        words.size == 1 -> words.first().firstCharacter()
        else -> address.firstCharacter()
    }
    return letters.uppercase().ifEmpty { "?" }
}

// An extended grapheme cluster: what is seen as one character, such as a flag or a joined emoji.
private val grapheme = Regex("\\X")

private fun String.firstCharacter(): String = grapheme.find(this)?.value.orEmpty()
