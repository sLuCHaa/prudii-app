package com.prudii.mail.rules

private const val LETTER = "[\\p{L}\\p{N}]"

// Bare "Anlage" and "приложение" also mean plant and app, so only their attachment phrasings count.
private val WORDS = listOf(
    "anhang", "anhänge", "anhängen", "anbei", "angehängt\\p{L}*", "beigefügt\\p{L}*", "beiliegend\\p{L}*",
    "in der anlage", "als anlage",
    "attach\\p{L}*", "enclosed",
    "adjunt\\p{L}*", "anex\\p{L}*",
    "pièces? jointes?", "ci-joint\\p{L}*", "je joins",
    "вложени\\p{L}*", "прикрепл\\p{L}*", "прилага\\p{L}*",
)

private val ATTACHMENT_WORDS = Regex(
    "(?<!$LETTER)(?:${WORDS.joinToString("|")})(?!$LETTER)|附件|附檔|附上|随附|隨附",
    setOf(RegexOption.IGNORE_CASE),
)

/** True if [text] talks about an attached file. [text] is only what the user wrote: no quote, no signature. */
fun mentionsAttachment(text: String): Boolean = ATTACHMENT_WORDS.containsMatchIn(text)
