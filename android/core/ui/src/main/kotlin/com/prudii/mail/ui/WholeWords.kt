package com.prudii.mail.ui

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.times

/**
 * Keeps words whole: [size], and only where a single word is wider than the line, the largest smaller size at which it fits.
 * Never below half of [size]; a word that is still too long breaks as usual.
 */
class WholeWords(private val size: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        for (step in 0..STEPS) {
            val tried = (1f - step * .5f / STEPS) * size
            if (!performLayout(constraints, text, tried).breaksWords()) return tried
        }
        return size
    }

    override fun equals(other: Any?) = other is WholeWords && other.size == size

    override fun hashCode() = size.hashCode()

    private companion object {
        const val STEPS = 20
    }
}

/** Whether a line ends between two letters or digits. Scripts without spaces may break there. */
internal fun TextLayoutResult.breaksWords(): Boolean {
    val text = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && inWord(text[end - 1]) && inWord(text[end])
    }
}

private fun inWord(char: Char) = char.isLetterOrDigit() && !Character.isIdeographic(char.code)

/** Lets a server name or an address break after its dots and before its port, not in the middle of a word or number. */
fun String.breakable(): String = replace(Regex("[.@:](?=[^\\s])")) { it.value + ZERO_WIDTH_SPACE }

private const val ZERO_WIDTH_SPACE = "\u200B"
