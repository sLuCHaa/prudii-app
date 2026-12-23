package com.prudii.mail.rules

private val REPLY_PREFIX = Regex("^(?:\\s*(?:re|aw|sv|antw|odp)\\s*(?:\\[\\d+])?\\s*:)+\\s*", RegexOption.IGNORE_CASE)
private val FORWARD_PREFIX = Regex("^(?:\\s*(?:fwd|fw|wg)\\s*:)+\\s*", RegexOption.IGNORE_CASE)

/** "Re: " once, whatever prefixes a mail program put before (AW:, SV:, RE:). */
fun replySubject(subject: String): String {
    val base = REPLY_PREFIX.replace(subject.trim(), "").trim()
    return if (base.isEmpty()) "Re:" else "Re: $base"
}

fun forwardSubject(subject: String): String {
    val base = FORWARD_PREFIX.replace(subject.trim(), "").trim()
    return if (base.isEmpty()) "Fwd:" else "Fwd: $base"
}

/**
 * The chain of an answer, as in `threading.ts`: what the original carries (its References, else its In-Reply-To), then its own
 * Message-ID, each once. Without a Message-ID there is nothing to refer to.
 */
fun replyReferences(references: List<String>, inReplyTo: String?, messageId: String?): List<String> {
    val id = messageId?.trim().orEmpty()
    if (id.isEmpty()) return emptyList()
    val prior = references.flatMap { it.split(Regex("\\s+")) }.filter { it.isNotEmpty() }
        .ifEmpty { inReplyTo?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty() }
    return (prior + id).distinct()
}

data class ReplyRecipients(val to: List<Recipient>, val cc: List<Recipient>) {
    override fun toString() = "ReplyRecipients(redacted)"
}

private fun key(address: String) = address.trim().lowercase()

private fun parsed(texts: List<String>): List<Recipient> =
    texts.flatMap { parseAddresses(it) }.filter { it.address.isNotBlank() }

/**
 * To is the Reply-To, else the sender; "reply to all" puts the other recipients into Cc, without the own addresses and without
 * doubles. On an own mail (the sender is one of [own]) the answer goes to its recipients. [own] holds addresses in any case.
 */
fun replyRecipients(all: Boolean, from: Recipient, replyTo: List<String>, recipients: List<String>, own: Set<String>): ReplyRecipients {
    val mine = own.map(::key).toSet()
    val others = parsed(recipients)
    val seen = mutableSetOf<String>()
    fun unique(list: List<Recipient>) = list.filter { seen.add(key(it.address)) }
    if (key(from.address) in mine) {
        val to = unique(others.filter { key(it.address) !in mine }.ifEmpty { others })
        return ReplyRecipients(to, emptyList())
    }
    val to = unique(parsed(replyTo).ifEmpty { listOf(from) })
    if (!all) return ReplyRecipients(to, emptyList())
    seen += mine
    // With a Reply-To the sender is not in To any more; he still gets the answer.
    return ReplyRecipients(to, unique(listOf(from) + others))
}

/** "Reply to all" only makes sense with more than one other person involved. */
fun canReplyAll(from: Recipient, replyTo: List<String>, recipients: List<String>, own: Set<String>): Boolean {
    val r = replyRecipients(true, from, replyTo, recipients, own)
    return r.to.size + r.cc.size > 1
}
