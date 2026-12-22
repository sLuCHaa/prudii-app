package com.prudii.mail.mail.imap

import com.prudii.mail.data.db.FolderRole
import java.util.Locale
import org.eclipse.angus.mail.imap.protocol.BASE64MailboxDecoder

/** A folder as LIST reports it. [path] is the name for the server, in modified UTF-7. */
internal data class ListedFolder(val path: String, val attributes: List<String>, val delimiter: Char?)

private val ATTRIBUTE_ROLES = mapOf(
    "\\inbox" to FolderRole.INBOX,
    "\\sent" to FolderRole.SENT,
    "\\drafts" to FolderRole.DRAFTS,
    "\\trash" to FolderRole.TRASH,
    "\\junk" to FolderRole.SPAM,
    "\\archive" to FolderRole.ARCHIVE,
    "\\all" to FolderRole.ALL,
    "\\flagged" to FolderRole.STARRED,
    "\\important" to FolderRole.IMPORTANT,
)

private val NAME_ROLES: Map<String, FolderRole> = buildMap {
    fun add(role: FolderRole, vararg names: String) = names.forEach { put(it, role) }
    add(FolderRole.INBOX, "inbox")
    add(FolderRole.SENT, "sent", "sent mail", "sent items", "sent messages", "gesendet", "envoy\u00e9s", "enviados")
    add(FolderRole.DRAFTS, "drafts", "draft", "entw\u00fcrfe", "brouillons", "borradores")
    add(
        FolderRole.TRASH,
        "trash", "deleted items", "deleted", "deleted messages", "papierkorb", "bin", "corbeille", "papelera",
    )
    add(FolderRole.SPAM, "spam", "junk", "junk e-mail", "junk-e-mail", "bulk mail")
    add(FolderRole.ARCHIVE, "archive")
    // Not an archive: these hold a copy of everything.
    add(FolderRole.ALL, "all mail", "alle nachrichten", "tous les messages")
}

private val NOT_SELECTABLE = listOf("\\noselect", "\\nonexistent")

/** The readable form of a server path (modified UTF-7 decoded). */
internal fun displayPath(path: String): String =
    try {
        BASE64MailboxDecoder.decode(path)
    } catch (_: RuntimeException) {
        path
    }

internal fun displayName(path: String, delimiter: Char?): String {
    val decoded = displayPath(path)
    val name = if (delimiter != null) decoded.substringAfterLast(delimiter) else decoded
    return name.ifEmpty { decoded }
}

internal fun isSelectable(attributes: List<String>) =
    attributes.none { it.lowercase(Locale.ROOT) in NOT_SELECTABLE }

private fun attributeRole(attributes: List<String>): FolderRole? =
    attributes.firstNotNullOfOrNull { ATTRIBUTE_ROLES[it.lowercase(Locale.ROOT)] }

private fun nameRole(path: String, delimiter: Char?): FolderRole? {
    val decoded = displayPath(path)
    if (decoded.equals("INBOX", ignoreCase = true)) return FolderRole.INBOX
    val last = displayName(path, delimiter).lowercase(Locale.ROOT)
    return NAME_ROLES[last]
}

/** The role of one folder: a special-use attribute beats the name. */
fun folderRole(path: String, attributes: List<String>, delimiter: Char?): FolderRole =
    attributeRole(attributes) ?: nameRole(path, delimiter) ?: FolderRole.CUSTOM

/**
 * The roles of all folders of an account. Every role but CUSTOM goes to one folder only: first
 * those with an attribute, then those named like it; the others become CUSTOM.
 */
internal fun assignRoles(folders: List<ListedFolder>): List<FolderRole> {
    val roles = Array(folders.size) { FolderRole.CUSTOM }
    val taken = mutableSetOf<FolderRole>()
    folders.forEachIndexed { i, f ->
        val role = attributeRole(f.attributes)
        if (role != null && taken.add(role)) roles[i] = role
    }
    folders.forEachIndexed { i, f ->
        if (attributeRole(f.attributes) != null) return@forEachIndexed
        val role = nameRole(f.path, f.delimiter)
        if (role != null && taken.add(role)) roles[i] = role
    }
    return roles.toList()
}
