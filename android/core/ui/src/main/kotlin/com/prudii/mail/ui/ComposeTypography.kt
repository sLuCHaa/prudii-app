package com.prudii.mail.ui

import androidx.compose.ui.text.font.FontFamily

/** The fonts of outgoing mail, as on the desktop (src/lib/outgoingHtml.ts); the stack is what goes into the mail. */
enum class ComposeFont(val label: String, val stack: String) {
    PRUDII("Prudii", "Bahnschrift, 'Avenir Next', Avenir, 'Segoe UI', sans-serif"),
    ARIAL("Arial", "Arial, Helvetica, sans-serif"),
    VERDANA("Verdana", "Verdana, Geneva, sans-serif"),
    TREBUCHET("Trebuchet MS", "'Trebuchet MS', Helvetica, sans-serif"),
    GEORGIA("Georgia", "Georgia, 'Times New Roman', serif"),
    TIMES("Times New Roman", "'Times New Roman', Times, serif"),
    COURIER("Courier New", "'Courier New', Courier, monospace"),
}

/** Sizes in pt, as on the desktop. */
val COMPOSE_SIZES = listOf(10, 11, 12, 14, 16)
const val DEFAULT_COMPOSE_SIZE = 11

/** The waits before a mail goes out, in seconds. */
val UNDO_SECONDS = listOf(0, 3, 5, 10, 15, 30)
const val DEFAULT_UNDO_SECONDS = 5

/** Line height of outgoing mail, as on the desktop. */
const val OUTGOING_LINE_HEIGHT = "1.5"

/** True if the mail has to carry its own font: only then it goes out as HTML for this reason. */
fun composeStyled(font: ComposeFont, sizePt: Int) = font != ComposeFont.PRUDII || sizePt != DEFAULT_COMPOSE_SIZE

/**
 * The family a font is shown in on the device: the closest Android has. Null for the font of the app, which the theme sets.
 * Only a sample uses it; the mail itself carries [ComposeFont.stack].
 */
val ComposeFont.family: FontFamily?
    get() = when (this) {
        ComposeFont.PRUDII -> null
        ComposeFont.ARIAL, ComposeFont.VERDANA, ComposeFont.TREBUCHET -> FontFamily.SansSerif
        ComposeFont.GEORGIA, ComposeFont.TIMES -> FontFamily.Serif
        ComposeFont.COURIER -> FontFamily.Monospace
    }
