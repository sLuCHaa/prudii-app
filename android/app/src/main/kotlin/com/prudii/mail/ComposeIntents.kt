package com.prudii.mail

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.core.content.IntentCompat
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.FileState
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.parseAddresses
import com.prudii.mail.rules.parseMailto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Marks an intent whose draft is made: a turn of the screen or a return from the recent apps makes no second one. */
internal const val EXTRA_HANDLED = "com.prudii.mail.composeHandled"

private const val MAX_SUBJECT = 998
private const val MAX_FILES = 50
private const val MAX_RECIPIENTS = 100
private const val MAX_ADDRESS = 254
private const val MAX_NAME = 200
private const val MAX_ENTRY = 1_000
private const val FILE_MILLIS = 120_000L
private val LINE_BREAKS = Regex("[\\r\\n]+")

/** What was left out of a draft from another app. */
internal enum class Note { FILE_REFUSED, FILE_FAILED, FILE_TOO_LARGE, NO_SPACE, TEXT_CUT, RECIPIENTS_CUT }

internal sealed interface Handled {
    /** Not a writing intent, or already done. */
    data object Skipped : Handled
    data object NoAccount : Handled

    /** The draft is made and can open. [later] ends when the files are attached (or given up); it never fails. */
    data class Opened(val draftId: Long, val notes: Set<Note>, val later: Deferred<Set<Note>>) : Handled
}

/** The first [n] characters, without half of a surrogate pair at the end. */
internal fun String.safeTake(n: Int): String {
    if (length <= n) return this
    val end = if (n > 0 && this[n - 1].isHighSurrogate()) n - 1 else n
    return substring(0, end)
}

/** True for the intents that ask to write a mail. */
internal fun isWriteIntent(intent: Intent?): Boolean = try {
    when (intent?.action) {
        Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> intent.data?.scheme.equals("mailto", ignoreCase = true)
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> true
        else -> false
    }
} catch (_: RuntimeException) {
    false
}

/**
 * Turns a "write" intent from another app into exactly one draft. Nothing is sent. Nothing here logs addresses, subjects,
 * texts or file names. The draft opens at once; the files follow, a loading row each (it blocks sending until the file is
 * in), each with a time limit.
 */
internal class ComposeIntents(
    private val context: Context,
    private val sync: AppSync,
    private val bridge: ComposeBridge,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val done = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<Intent, Boolean>()))

    suspend fun handle(intent: Intent): Handled {
        if (!isWriteIntent(intent)) return Handled.Skipped
        // Before anything is awaited, so that a second call with the same intent finds it done.
        val marked = try { intent.getBooleanExtra(EXTRA_HANDLED, false) } catch (_: RuntimeException) { false }
        if (marked || !done.add(intent) || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return Handled.Skipped
        try { intent.putExtra(EXTRA_HANDLED, true) } catch (_: RuntimeException) { }

        val notes = mutableSetOf<Note>()
        var to = emptyList<String>()
        var cc = emptyList<String>()
        var bcc = emptyList<String>()
        var subject = ""
        var body = ""
        val mailto = try {
            intent.data?.takeIf { it.scheme.equals("mailto", ignoreCase = true) }?.let { parseMailto(it.toString()) }
        } catch (_: RuntimeException) {
            null
        }
        if (mailto != null) {
            to = mailto.to; cc = mailto.cc; bcc = mailto.bcc; subject = mailto.subject; body = mailto.body
        }
        // Mail apps also pass the parts as extras.
        if (to.isEmpty()) to = strings(intent, Intent.EXTRA_EMAIL)
        if (cc.isEmpty()) cc = strings(intent, Intent.EXTRA_CC)
        if (bcc.isEmpty()) bcc = strings(intent, Intent.EXTRA_BCC)
        if (subject.isEmpty()) subject = text(intent, Intent.EXTRA_SUBJECT).safeTake(MAX_SUBJECT * 4).replace(LINE_BREAKS, " ").trim()
        if (body.isEmpty()) body = text(intent, Intent.EXTRA_TEXT)
        if (body.length > MAX_QUOTE_CHARS) {
            body = body.safeTake(MAX_QUOTE_CHARS)
            notes += Note.TEXT_CUT
        }

        // Everything that can fail on the input is done before the draft exists. The row stays small: at most 100 people,
        // addresses up to 254 and names up to 200 characters, the subject up to 998, the text up to 200,000.
        var budget = MAX_RECIPIENTS
        var cut = false
        fun people(list: List<String>): List<Recipient> {
            val found = list.take(MAX_RECIPIENTS + 1).flatMap { parseAddresses(it.safeTake(MAX_ENTRY)) }
                .filter { (it.address.length <= MAX_ADDRESS).also { ok -> if (!ok) cut = true } }
                .map { r -> if (r.name.length > MAX_NAME) { cut = true; Recipient(r.address, r.name.safeTake(MAX_NAME)) } else r }
                .distinctBy { it.address.lowercase() }
            if (list.size > MAX_RECIPIENTS || found.size > budget) cut = true
            return found.take(budget).also { budget -= it.size }
        }
        val toList = people(to)
        val ccList = people(cc)
        val bccList = people(bcc)
        if (cut) notes += Note.RECIPIENTS_CUT
        val uris = if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) streams(intent) else emptyList()
        val sources = uris.take(MAX_FILES)
        if (uris.size > MAX_FILES) notes += Note.FILE_FAILED
        val accepted = sources.filter { foreign(it) }
        if (accepted.size < sources.size) notes += Note.FILE_REFUSED

        val id = bridge.newDraft(null) { d ->
            d.copy(
                to = toList, cc = ccList, bcc = bccList, subject = subject.safeTake(MAX_SUBJECT),
                text = if (body.isEmpty()) d.text else body + d.text,
            )
        } ?: return Handled.NoAccount

        // From here nothing throws: the draft is made, and what goes wrong with a file only becomes a note.
        val later = scope.async { attach(id, accepted) }
        return Handled.Opened(id, notes, later)
    }

    private suspend fun attach(id: Long, uris: List<Uri>): Set<Note> {
        val notes = mutableSetOf<Note>()
        if (uris.isEmpty()) return notes
        // One loading row each: the draft cannot be sent before the files are in.
        val rows = try {
            val pending = uris.map { uri ->
                val name = try { bridge.nameOf(uri) } catch (e: CancellationException) { throw e } catch (_: Exception) { "file" }
                DraftFileEntity(
                    draftId = id, name = name, mime = "application/octet-stream", bytes = 0, file = null, originalFile = null, originalBytes = null,
                    useOriginal = false, locationRemoved = false, contentId = null, state = FileState.LOADING, source = null,
                )
            }
            sync.drafts.addPending(id, pending)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        for ((index, uri) in uris.withIndex()) {
            val result = try {
                withTimeoutOrNull(FILE_MILLIS) { bridge.addFile(id, uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AddResult.Unreadable
            }
            try {
                rows.getOrNull(index)?.let { sync.drafts.removeFile(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            when (result) {
                is AddResult.Added -> {}
                AddResult.TooLarge -> notes += Note.FILE_TOO_LARGE
                AddResult.NoSpace -> notes += Note.NO_SPACE
                else -> notes += Note.FILE_FAILED
            }
        }
        return notes
    }

    /** Only a file another app offers: a `content://` address that is not of this app. */
    private fun foreign(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        val authority = uri.authority.orEmpty().substringAfterLast('@').lowercase()
        return !authority.startsWith(context.packageName.lowercase())
    }

    private fun strings(intent: Intent, key: String): List<String> = try {
        intent.getStringArrayExtra(key)?.toList().orEmpty().filter { it.isNotBlank() }.take(MAX_RECIPIENTS + 1)
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun text(intent: Intent, key: String): String = try {
        intent.getCharSequenceExtra(key)?.toString()
            ?: intent.getCharSequenceArrayListExtra(key)?.joinToString("\n")
            ?: ""
    } catch (_: RuntimeException) {
        ""
    }

    private fun streams(intent: Intent): List<Uri> {
        val found = mutableListOf<Uri>()
        try {
            (IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Parcelable::class.java) as? Uri)?.let { found += it }
        } catch (_: RuntimeException) {
        }
        try {
            val list: List<Any?> = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Parcelable::class.java).orEmpty()
            found += list.filterIsInstance<Uri>()
        } catch (_: RuntimeException) {
        }
        if (found.isEmpty()) {
            try {
                val clip = intent.clipData
                if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { found += it }
            } catch (_: RuntimeException) {
            }
        }
        return found.distinct()
    }
}
