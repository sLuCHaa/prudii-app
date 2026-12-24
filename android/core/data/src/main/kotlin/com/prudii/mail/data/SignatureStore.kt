package com.prudii.mail.data

import java.io.File
import java.io.IOException

/**
 * The HTML signature of each account, one file `<accountId>.html` in [root]. The text is the user's own and is never
 * logged. An account ID that is not a plain name is refused, so a file never lands outside the folder.
 */
class SignatureStore(private val root: File) {
    /** The signature of the account; null: none, or the file cannot be read. */
    fun html(accountId: String): String? {
        val file = fileOf(accountId) ?: return null
        return try {
            if (file.isFile) file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() } else null
        } catch (_: IOException) {
            null
        }
    }

    /** Saves the signature through a temporary file; null or blank removes it. */
    @Synchronized
    fun set(accountId: String, html: String?) {
        val file = fileOf(accountId) ?: return
        if (html.isNullOrBlank()) {
            file.delete()
            return
        }
        root.mkdirs()
        val temp = File(root, "$accountId.tmp")
        try {
            temp.writeText(html, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) throw IOException("signature not saved")
            }
        } finally {
            temp.delete()
        }
    }

    /** The account is gone: so is its signature. */
    fun forget(accountId: String) = set(accountId, null)

    private fun fileOf(accountId: String): File? =
        if (PLAIN_ID.matches(accountId)) File(root, "$accountId.html") else null

    private companion object {
        val PLAIN_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
