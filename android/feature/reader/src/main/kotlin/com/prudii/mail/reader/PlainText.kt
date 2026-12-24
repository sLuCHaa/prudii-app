package com.prudii.mail.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

private const val CHUNK = 3_000

/** Marks the text of a mail for tests. */
internal const val MAIL_TEXT = "mail"

/**
 * A text mail, or the text of a mail whose page could not be shown. Quotes stand behind a line, a signature is fainter,
 * and addresses can be tapped if there is an [onLink]. In parts, as one huge Text can not be laid out.
 */
@Composable
fun PlainText(text: String, modifier: Modifier = Modifier, onLink: ((href: String, text: String) -> Unit)? = null) {
    val blocks = remember(text) { blocks(text) }
    val link = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outline
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    val open by rememberUpdatedState(onLink)
    Column(modifier.fillMaxWidth()) {
        blocks.forEachIndexed { i, block ->
            // From quote to quote the bar goes on.
            val nested = i > 0 && block.depth > 0 && blocks[i - 1].depth > 0
            if (i > 0 && !nested) Spacer(Modifier.height(12.dp))
            val quoted = Modifier.fillMaxWidth().drawBehind {
                val step = 12.dp.toPx()
                repeat(block.depth) { drawRect(line, Offset(it * step, 0f), Size(3.dp.toPx(), size.height)) }
            }.padding(start = (12 * block.depth).dp)
            chunks(block.text).forEachIndexed { n, part ->
                val shown = remember(part, link, onLink == null) {
                    if (onLink == null) AnnotatedString(part) else linked(part, link) { href, name -> open?.invoke(href, name) }
                }
                SelectionContainer {
                    Text(
                        shown, if (nested && n == 0) quoted.padding(top = 8.dp) else quoted, style = MaterialTheme.typography.bodyLarge,
                        color = if (block.depth > 0 || block.signature) faint else Color.Unspecified,
                    )
                }
            }
        }
    }
}

/** Lines that belong together: behind the same number of `>`, before or after the signature mark. */
internal data class TextBlock(val depth: Int, val text: String, val signature: Boolean = false)

private const val MAX_DEPTH = 5
private val QUOTE = Regex("^(?:> ?)+")

internal fun blocks(text: String): List<TextBlock> {
    val out = mutableListOf<TextBlock>()
    val lines = mutableListOf<String>()
    var depth = 0
    var signature = false
    fun finish() {
        if (lines.any { it.isNotBlank() }) out += TextBlock(depth, unwrap(lines), signature)
        lines.clear()
    }
    for (raw in text.trimEnd().lineSequence()) {
        val mark = QUOTE.find(raw)?.value.orEmpty()
        val level = mark.count { it == '>' }.coerceAtMost(MAX_DEPTH)
        val rest = raw.substring(mark.length)
        val signs = level == 0 && (rest == "-- " || rest == "--")
        if (level != depth || signs) {
            finish()
            // A quote ends the signature: some write their answer below.
            signature = signs || (signature && level == 0)
            depth = level
        }
        if (signs) continue
        lines += rest
    }
    finish()
    return out
}

/** Undoes the fixed line length of many text mails: a line is joined to the next if the next word had no room in it. */
internal fun unwrap(lines: List<String>): String {
    val longest = lines.filter { "://" !in it }.maxOfOrNull { it.trimEnd().length } ?: 0
    if (longest !in 60..80) return lines.joinToString("\n")
    return buildString {
        lines.forEachIndexed { i, line ->
            val next = lines.getOrNull(i + 1)
            val start = next?.firstOrNull()
            val joined = next != null && line.isNotBlank() && line[0].isLetterOrDigit() && start != null && start.isLetterOrDigit() &&
                !ITEM.containsMatchIn(next) && line.trimEnd().length + 1 + next.substringBefore(' ').length > longest
            append(if (joined) line.trimEnd() else line)
            if (next != null) append(if (joined) ' ' else '\n')
        }
    }
}

private val ITEM = Regex("^\\d{1,3}[.)] ")
private val ADDRESS = Regex("(?:https?://|www\\.)[^\\s<>\"]+|[\\w.+-]{1,64}@[\\w-]+(?:\\.[\\w-]+)+", RegexOption.IGNORE_CASE)

/** Start, end and target of the addresses in [text]. */
internal fun addresses(text: String): List<Triple<Int, Int, String>> = ADDRESS.findAll(text).map { m ->
    var found = m.value
    while (found.isNotEmpty() && (found.last() in ".,;:!?'*]}" || (found.last() == ')' && found.count { it == ')' } > found.count { it == '(' }))) found = found.dropLast(1)
    val target = when {
        found.contains("://") -> found
        found.startsWith("www.", ignoreCase = true) -> "https://$found"
        else -> "mailto:$found"
    }
    Triple(m.range.first, m.range.first + found.length, target)
}.toList()

private fun linked(text: String, colour: Color, onLink: (String, String) -> Unit): AnnotatedString = buildAnnotatedString {
    append(text)
    val look = TextLinkStyles(SpanStyle(color = colour, textDecoration = TextDecoration.Underline))
    for ((from, to, href) in addresses(text)) {
        addLink(LinkAnnotation.Clickable(href, look) { onLink(href, text.substring(from, to)) }, from, to)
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
