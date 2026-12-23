package com.prudii.mail

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import com.prudii.mail.data.AddResult
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.parseAddresses
import com.prudii.mail.rules.parseMailto

/** Marks an intent whose draft is made: a turn of the screen or a return from the recent apps makes no second one. */
internal const val EXTRA_HANDLED = "com.prudii.mail.composeHandled"

private const val MAX_SUBJECT = 998
private const val MAX_FILES = 50

/** What was left out of a draft from another app. */
internal enum class Note { FILE_REFUSED, FILE_FAILED, TEXT_CUT }

internal sealed interface Handled {
    /** Not a writing intent, or already done. */
    data object Skipped : Handled
    data object NoAccount : Handled
    data class Opened(val draftId: Long, val notes: Set<Note>) : Handled
}

/** True for the intents that ask to write a mail. */
internal fun isWriteIntent(intent: Intent?): Boolean = when (intent?.action) {
    Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> intent.data?.scheme.equals("mailto", ignoreCase = true)
    Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> true
    else -> false
}

/**
 * Turns a "write" intent from another app into exactly one draft. Nothing is sent. Nothing here logs addresses, subjects,
 * texts or file names.
 */
internal class ComposeIntents(private val context: Context, private val sync: AppSync, private val bridge: ComposeBridge) {
    suspend fun handle(intent: Intent): Handled {
        if (!isWriteIntent(intent)) return Handled.Skipped
        // Before anything is awaited, so that a second call with the same intent finds it done.
        if (intent.getBooleanExtra(EXTRA_HANDLED, false) || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return Handled.Skipped
        intent.putExtra(EXTRA_HANDLED, true)

        val notes = mutableSetOf<Note>()
        var to = emptyList<String>()
        var cc = emptyList<String>()
        var bcc = emptyList<String>()
        var subject = ""
        var body = ""
        val mailto = intent.data?.takeIf { it.scheme.equals("mailto", ignoreCase = true) }?.let { parseMailto(it.toString()) }
        if (mailto != null) {
            to = mailto.to; cc = mailto.cc; bcc = mailto.bcc; subject = mailto.subject; body = mailto.body
        }
        // Mail apps also pass the parts as extras.
        if (to.isEmpty()) to = strings(intent, Intent.EXTRA_EMAIL)
        if (cc.isEmpty()) cc = strings(intent, Intent.EXTRA_CC)
        if (bcc.isEmpty()) bcc = strings(intent, Intent.EXTRA_BCC)
        if (subject.isEmpty()) subject = text(intent, Intent.EXTRA_SUBJECT).replace(Regex("[\\r\\n]+"), " ").trim()
        if (body.isEmpty()) body = text(intent, Intent.EXTRA_TEXT)
        if (body.length > MAX_QUOTE_CHARS) {
            body = body.take(MAX_QUOTE_CHARS)
            notes += Note.TEXT_CUT
        }

        val uris = if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) streams(intent) else emptyList()
        val id = bridge.newDraft(null) { d ->
            d.copy(
                to = recipients(to), cc = recipients(cc), bcc = recipients(bcc), subject = subject.take(MAX_SUBJECT),
                text = if (body.isEmpty()) d.text else body + d.text,
            )
        } ?: return Handled.NoAccount

        for (uri in uris.take(MAX_FILES)) {
            if (!foreign(uri)) {
                notes += Note.FILE_REFUSED
                continue
            }
            val result = try {
                bridge.addFile(id, uri)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                AddResult.Unreadable
            }
            if (result !is AddResult.Added) notes += Note.FILE_FAILED
        }
        if (uris.size > MAX_FILES) notes += Note.FILE_FAILED
        return Handled.Opened(id, notes)
    }

    /** Only a file another app offers: a `content://` address that is not of this app. */
    private fun foreign(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        val authority = uri.authority.orEmpty().substringAfterLast('@').lowercase()
        return !authority.startsWith(context.packageName.lowercase())
    }

    private fun recipients(list: List<String>): List<Recipient> = list.flatMap { parseAddresses(it) }.distinctBy { it.address.lowercase() }

    private fun strings(intent: Intent, key: String): List<String> = try {
        intent.getStringArrayExtra(key)?.toList().orEmpty().filter { it.isNotBlank() }
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun text(intent: Intent, key: String): String = try {
        intent.getCharSequenceExtra(key)?.toString().orEmpty()
    } catch (_: RuntimeException) {
        ""
    }

    private fun streams(intent: Intent): List<Uri> {
        val found = mutableListOf<Uri>()
        try {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { found += it }
        } catch (_: RuntimeException) {
        }
        try {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { found += it }
        } catch (_: RuntimeException) {
        }
        if (found.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { found += it }
        }
        return found.distinct()
    }
}
