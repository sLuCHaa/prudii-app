package com.prudii.mail.settings

import com.prudii.mail.ui.Accent

internal fun accentName(accent: Accent): Int = when (accent) {
    Accent.TERRACOTTA -> R.string.display_palette_terracotta
    Accent.BLUE -> R.string.display_accent_blue
    Accent.PURPLE -> R.string.display_accent_purple
    Accent.GREEN -> R.string.display_accent_green
    Accent.TEAL -> R.string.display_accent_teal
    Accent.ORANGE -> R.string.display_accent_orange
    Accent.PINK -> R.string.display_accent_pink
    Accent.RED -> R.string.display_accent_red
    Accent.AMBER -> R.string.display_accent_amber
    Accent.SYSTEM -> R.string.display_palette_system
}
