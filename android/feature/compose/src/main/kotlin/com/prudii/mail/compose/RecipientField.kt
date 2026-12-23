package com.prudii.mail.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.parseAddresses
import com.prudii.mail.rules.usableAddress
import kotlinx.coroutines.CancellationException

internal enum class InvalidReason { AT, FORM }

/** Why nobody could get mail at this address; null: it is fine. */
internal fun invalidReason(recipient: Recipient): InvalidReason? = when {
    usableAddress(recipient.address) != null -> null
    '@' !in recipient.address -> InvalidReason.AT
    else -> InvalidReason.FORM
}

private val SEPARATORS = charArrayOf(',', ';', '\n', '\r')

/**
 * What the recipient field holds: the chips, the text still being typed, and the chip marked for removal. A chip is made at a
 * comma, semicolon or line break, at a space after a complete address, on Enter, when the field loses focus and on paste.
 * Nothing typed is dropped: [text] gives chips and pending text together. Addresses and names never appear in logs.
 */
internal class RecipientEntry(initial: String) {
    var chips by mutableStateOf(emptyList<Recipient>())
        private set
    var input by mutableStateOf("")
        private set
    var selected by mutableStateOf<Int?>(null)
        private set

    init {
        parseAddresses(initial).forEach(::add)
    }

    private fun add(recipient: Recipient) {
        val address = recipient.address.trim()
        if (address.isEmpty() || chips.any { it.address.equals(address, ignoreCase = true) }) return
        chips = chips + Recipient(address, recipient.name.trim())
    }

    /** The field text was changed to [raw] (typed or pasted). */
    fun typed(raw: String, pasted: Boolean = false) {
        selected = null
        var rest = raw
        val cut = lastSeparator(raw)
        if (cut >= 0) {
            parseAddresses(raw.substring(0, cut)).forEach(::add)
            rest = raw.substring(cut + 1)
        }
        rest = rest.trimStart()
        if (rest.any(Char::isWhitespace) && '<' !in rest && '"' !in rest) {
            val words = rest.trim().split(Regex("\\s+"))
            // Several addresses, or one with a space behind it, are complete.
            if (words.all { usableAddress(it) != null } && (words.size > 1 || rest.last().isWhitespace())) {
                words.forEach { add(Recipient(it)) }
                rest = ""
            }
        }
        input = rest
        // A pasted list ends without a separator; what is complete then is not still being typed.
        if (pasted && rest.isNotBlank() && parseAddresses(rest).all { invalidReason(it) == null }) commit()
    }

    private fun lastSeparator(text: String): Int {
        var quoted = false
        var angle = false
        var escaped = false
        var cut = -1
        for ((i, ch) in text.withIndex()) {
            when {
                escaped -> escaped = false
                quoted && ch == '\\' -> escaped = true
                ch == '"' -> quoted = !quoted
                !quoted && ch == '<' -> angle = true
                !quoted && ch == '>' -> angle = false
                !quoted && !angle && ch in SEPARATORS -> cut = i
            }
        }
        return cut
    }

    /** Makes a chip of what is typed; the field lost the focus or Enter was pressed. */
    fun commit() {
        if (input.isNotBlank()) parseAddresses(input).forEach(::add)
        input = ""
        selected = null
    }

    /** Backspace in the field. False: the text has to handle it. First press marks the last chip, the second removes it. */
    fun backspace(): Boolean {
        if (input.isNotEmpty()) return false
        val mark = selected
        if (mark != null) {
            remove(mark)
            return true
        }
        if (chips.isEmpty()) return false
        selected = chips.lastIndex
        return true
    }

    fun remove(index: Int) {
        if (index !in chips.indices) return
        chips = chips.filterIndexed { i, _ -> i != index }
        selected = null
    }

    /** The chip becomes text again. */
    fun edit(index: Int) {
        commit()
        val chip = chips.getOrNull(index) ?: return
        chips = chips.filterIndexed { i, _ -> i != index }
        input = if (chip.name.isBlank()) chip.address else "${chip.name} <${chip.address}>"
    }

    fun pick(recipient: Recipient) {
        input = ""
        selected = null
        add(recipient)
    }

    /** Chips and pending text as the draft keeps them. */
    fun text(): String = listOf(recipientsText(chips), input.trim()).filter { it.isNotEmpty() }.joinToString(", ")
}

/** Where [tokens] start a name part (or, with [onlyStart], the whole text) of [text]. */
internal fun highlightRanges(text: String, tokens: List<String>, onlyStart: Boolean): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    for (token in tokens.filter { it.isNotEmpty() }) {
        if (onlyStart) {
            if (text.startsWith(token, ignoreCase = true)) ranges += 0 until token.length
            continue
        }
        for (i in text.indices) {
            val partStart = i == 0 || !text[i - 1].isLetterOrDigit()
            if (partStart && text.regionMatches(i, token, 0, token.length, ignoreCase = true)) ranges += i until i + token.length
        }
    }
    return ranges.sortedBy { it.first }
}

private fun initials(recipient: Recipient): String {
    val source = recipient.name.ifBlank { recipient.address.substringBefore('@') }
    return source.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }
}

/**
 * To, Cc or Bcc: chips and a text input. [value] is the text of the draft (chips and pending text); [onValueChange] gives the new
 * one. [suggest] is asked with what is typed; it runs off the main thread in the host.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecipientField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    suggest: suspend (String) -> List<Recipient>,
    tag: String,
    modifier: Modifier = Modifier,
    focusOnStart: Boolean = false,
    onFocused: () -> Unit = {},
    readOnly: Boolean = false,
) {
    // The field keeps the chips in its own state, like the other fields keep their text: the model only stores it.
    val entry = remember { RecipientEntry(value) }
    var field by remember { mutableStateOf(TextFieldValue(entry.input)) }
    var focused by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(entry.text()) }
    val requester = remember { FocusRequester() }
    var found by remember { mutableStateOf(emptyList<Recipient>()) }

    fun settle() {
        if (field.text != entry.input) field = TextFieldValue(entry.input, TextRange(entry.input.length))
        val text = entry.text()
        if (text != sent) {
            sent = text
            onValueChange(text)
        }
    }

    LaunchedEffect(Unit) { if (focusOnStart) runCatching { requester.requestFocus() } }
    LaunchedEffect(entry.input) {
        val typed = entry.input.trim()
        found = if (typed.isEmpty()) {
            emptyList()
        } else {
            try {
                suggest(typed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    val tokens = entry.input.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val offered = found.filter { s -> entry.chips.none { it.address.equals(s.address, ignoreCase = true) } }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.Top) {
            Text(
                label, Modifier.padding(top = 14.dp, end = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                entry.chips.forEachIndexed { index, recipient ->
                    Chip(
                        recipient, entry.selected == index,
                        onEdit = {
                            if (readOnly) return@Chip
                            entry.edit(index)
                            settle()
                            runCatching { requester.requestFocus() }
                        },
                        onRemove = {
                            if (readOnly) return@Chip
                            entry.remove(index)
                            settle()
                        },
                    )
                }
                BasicTextField(
                    value = field,
                    readOnly = readOnly,
                    onValueChange = {
                        entry.typed(it.text, pasted = it.text.length - field.text.length > 1)
                        field = if (it.text == entry.input) it else TextFieldValue(entry.input, TextRange(entry.input.length))
                        settle()
                    },
                    modifier = Modifier
                        .widthIn(min = 120.dp).heightIn(min = 48.dp)
                        .testTag(tag).focusRequester(requester)
                        .semantics { if (field.text.isEmpty()) contentDescription = label }
                        .onFocusChanged {
                            if (it.isFocused) {
                                if (!focused) onFocused()
                                focused = true
                            } else if (focused) {
                                focused = false
                                entry.commit()
                                settle()
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            when {
                                event.type != KeyEventType.KeyDown -> false
                                event.key == Key.Backspace && field.text.isEmpty() && entry.backspace() -> {
                                    settle()
                                    true
                                }
                                (event.key == Key.Enter || event.key == Key.NumPadEnter) && field.text.isNotBlank() -> {
                                    entry.commit()
                                    settle()
                                    true
                                }
                                else -> false
                            }
                        },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        entry.commit()
                        settle()
                    }),
                    decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { inner() } },
                )
            }
        }
        if (focused && offered.isNotEmpty()) {
            for (suggestion in offered) {
                Suggestion(suggestion, tokens) {
                    entry.pick(suggestion)
                    found = emptyList()
                    settle()
                }
            }
        }
    }
}

@Composable
private fun Chip(recipient: Recipient, selected: Boolean, onEdit: () -> Unit, onRemove: () -> Unit) {
    val reason = invalidReason(recipient)
    val reasonText = reason?.let { stringResource(if (it == InvalidReason.AT) R.string.compose_recipient_reason_at else R.string.compose_recipient_reason_form) }
    val shown = recipient.name.ifBlank { recipient.address }
    val who = if (recipient.name.isBlank()) recipient.address else "${recipient.name}, ${recipient.address}"
    val description = if (reasonText != null) stringResource(R.string.compose_recipient_chip_invalid, who, reasonText) else who
    val removeLabel = stringResource(R.string.compose_recipient_remove)
    val editLabel = stringResource(R.string.compose_recipient_edit)
    val selectedLabel = stringResource(R.string.compose_recipient_selected)
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.minimumInteractiveComponentSize().testTag("chip")
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (selected) stateDescription = selectedLabel
                customActions = listOf(CustomAccessibilityAction(removeLabel) { onRemove(); true })
            }
            .clickable(onClickLabel = editLabel, onClick = onEdit),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (reason != null) colors.errorContainer else colors.secondaryContainer,
            contentColor = if (reason != null) colors.onErrorContainer else colors.onSecondaryContainer,
            border = if (selected) BorderStroke(2.dp, colors.primary) else if (reason != null) BorderStroke(1.dp, colors.error) else null,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).widthIn(max = 280.dp)) {
                Text(shown, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (reasonText != null) Text(reasonText, style = MaterialTheme.typography.labelSmall, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun Suggestion(recipient: Recipient, tokens: List<String>, onPick: () -> Unit) {
    val mark = SpanStyle(fontWeight = FontWeight.Bold, background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer)
    fun marked(text: String, onlyStart: Boolean): AnnotatedString = buildAnnotatedString {
        append(text)
        for (range in highlightRanges(text, tokens, onlyStart)) addStyle(mark, range.first, range.last + 1)
    }
    val who = if (recipient.name.isBlank()) recipient.address else "${recipient.name}, ${recipient.address}"
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("suggestion")
            .semantics(mergeDescendants = true) { contentDescription = who }
            .clickable(onClick = onPick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Text(initials(recipient), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            if (recipient.name.isBlank()) {
                Text(marked(recipient.address, onlyStart = true), maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                Text(marked(recipient.name, onlyStart = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    marked(recipient.address, onlyStart = true), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
