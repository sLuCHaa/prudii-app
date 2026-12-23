package com.prudii.mail.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

private const val CHUNK = 3_000

/** Marks the text of a mail for tests. */
internal const val MAIL_TEXT = "mail"

/** A text mail, or the text of a mail whose page could not be shown. In parts, as one huge Text can not be laid out. */
@Composable
fun PlainText(text: String, modifier: Modifier = Modifier) {
    val parts = remember(text) { chunks(text) }
    Column(modifier.fillMaxWidth()) {
        for (part in parts) SelectionContainer { Text(part, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge) }
    }
}

/** Parts of whole lines, small enough to lay out one by one. Only a line that is longer than a part is cut. */
internal fun chunks(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val parts = mutableListOf<String>()
    val part = StringBuilder()
    fun finish() {
        parts += part.toString()
        part.clear()
    }
    var started = false
    for (line in text.lineSequence()) {
        if (started && part.length + line.length >= CHUNK) {
            finish()
            started = false
        }
        var from = 0
        while (line.length - from > CHUNK) {
            val space = (from + CHUNK - 1 downTo from + CHUNK / 2 + 1).firstOrNull { line[it] == ' ' }
            var end = if (space != null) space + 1 else from + CHUNK
            if (line[end - 1].isHighSurrogate()) end--
            parts += line.substring(from, end)
            from = end
        }
        if (started) part.append('\n')
        part.append(line, from, line.length)
        started = true
    }
    if (started) finish()
    return parts
}
