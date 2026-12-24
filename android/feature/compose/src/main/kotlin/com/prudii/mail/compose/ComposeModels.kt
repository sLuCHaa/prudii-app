package com.prudii.mail.compose

import android.net.Uri
import com.prudii.mail.data.AddResult
import com.prudii.mail.data.DraftWithFiles
import com.prudii.mail.data.QueueMail
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.parseAddresses
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.flow.Flow

/** An account a mail can go out from. [color] is the dot next to the address. Address and title never appear in logs. */
data class SenderAccount(val id: String, val address: String, val title: String, val color: Int, val canSend: Boolean) {
    override fun toString() = "SenderAccount(redacted)"
}

/** What the screen needs from the app. Nothing here may throw with addresses, subjects or texts. */
interface ComposeHost {
    fun draft(id: Long): Flow<DraftWithFiles?>
    fun accounts(): Flow<List<SenderAccount>>

    /** False: the draft is in the outbox or gone; nothing was changed. */
    suspend fun save(draft: DraftEntity): Boolean
    /** False: the draft is not editable any more (in the outbox or gone); nothing was deleted. */
    suspend fun discard(draftId: Long): Boolean
    suspend fun suggestions(typed: String): List<Recipient>
    /** The name the user sees for a picked file (the host may ask the provider); never throws. */
    suspend fun nameOf(uri: Uri): String
    suspend fun addFile(draftId: Long, uri: Uri): AddResult
    suspend fun removeFile(fileId: Long)
    suspend fun useOriginal(fileId: Long, on: Boolean)
    suspend fun send(draftId: Long): QueueMail

    /** Whether the draft already sits in the outbox (after a send that ended in an error). */
    suspend fun isQueued(draftId: Long): Boolean = false

    /** Goes on loading the files a forward takes from the original; called when the screen opens, also after a restart. */
    fun resume(draftId: Long) {}

    /** Loads a file again that could not be taken from the original. */
    suspend fun retryDraftFile(fileId: Long) {}

    /** The HTML signature that goes into a draft of this kind from this account (the switches count); null: none. */
    suspend fun accountSignatureHtml(accountId: String, kind: DraftKind): String? = null

    /** The draft's own copy of the HTML signature; null: no copy yet, empty: left out for this mail. */
    suspend fun draftSignature(draftId: Long): String? = null

    /** Stores the draft's copy; null removes it, empty marks "left out for this mail". */
    suspend fun setDraftSignature(draftId: Long, html: String?): Boolean = true
}

enum class ComposeField { FROM, TO, CC, BCC, SUBJECT, BODY }

/** Why the screen goes away; the activity tells the user. */
/** [SENT]: the mail is in the outbox; the activity shows "Undo". */
enum class ComposeClosed { EMPTY, KEPT, DISCARDED, ACCOUNT_GONE, GONE, SENT }

enum class ComposeNotice { SAVE_FAILED, DISCARD_FAILED, NO_SPACE, UNREADABLE, SEND_FAILED }

enum class PendingState { LOADING, FAILED, TOO_LARGE }

/** A picked file that is not in the draft (yet, or not at all). [uri] is kept for "try again". */
data class PendingFile(val key: Long, val name: String, val uri: Uri, val state: PendingState) {
    override fun toString() = "PendingFile(redacted)"
}

/** The fields as the user sees them. Addresses are text until they are saved. */
data class ComposeForm(
    val accountId: String,
    val to: TextFieldValue,
    val cc: TextFieldValue,
    val bcc: TextFieldValue,
    val subject: TextFieldValue,
    val body: TextFieldValue,
    val showCopies: Boolean,
) {
    override fun toString() = "ComposeForm(redacted)"
}

sealed interface ComposeUi {
    data object Loading : ComposeUi
    data class Editing(
        val form: ComposeForm,
        val files: List<DraftFileEntity>,
        val accounts: List<SenderAccount>,
        /** When the last save worked; null: not yet. */
        val savedAt: Long?,
        val notice: ComposeNotice?,
        val focus: ComposeField?,
        val pending: List<PendingFile> = emptyList(),
        /** The mail is being saved and queued: nothing can be changed and the button is off. */
        val sending: Boolean = false,
        val blocker: SendBlocker? = null,
        /** The text speaks of an attachment and there is none: the screen asks. */
        val askAttachment: Boolean = false,
        /** The quoted original as text (collapsed in the screen); null: none. */
        val quote: String? = null,
        val kind: DraftKind = DraftKind.NEW,
        /** The mail this one answers or forwards; the tablet shows it beside the draft. */
        val originalId: Long? = null,
        /** The HTML signature shown as a block below the text; null: none, or left out for this mail. */
        val signatureHtml: String? = null,
    ) : ComposeUi {
        override fun toString() = "Editing(redacted)"
    }
}

/**
 * The old signature at the end of the text, on a line of its own, is replaced by the new one. Anything else stays as it is:
 * a signature the user has changed or removed is theirs now, and text they wrote is never touched.
 */
internal fun swapSignature(body: TextFieldValue, old: String, new: String): TextFieldValue {
    val o = old.trim()
    val n = new.trim()
    if (o == n) return body
    val text = body.text.trimEnd()
    // The old sender had no signature: an untouched (blank) text gets the new one, text the user wrote does not.
    if (o.isEmpty()) {
        if (n.isEmpty() || text.isNotEmpty()) return body
        val block = "\n\n" + n
        val at = body.selection
        return TextFieldValue(block, androidx.compose.ui.text.TextRange(at.start.coerceAtMost(block.length), at.end.coerceAtMost(block.length)))
    }
    if (!text.endsWith(o)) return body
    val before = text.dropLast(o.length)
    if (before.isNotEmpty() && !before.endsWith("\n")) return body
    val swapped = if (n.isEmpty()) before.trimEnd() else before + n
    val cursor = body.selection
    return TextFieldValue(swapped, androidx.compose.ui.text.TextRange(cursor.start.coerceAtMost(swapped.length), cursor.end.coerceAtMost(swapped.length)))
}

internal fun recipientsText(list: List<Recipient>): String = list.joinToString(", ") {
    if (it.name.isBlank()) it.address else "\"${it.name.replace("\\", "\\\\").replace("\"", "\\\"")}\" <${it.address}>"
}

internal fun recipientsOf(text: String): List<Recipient> = parseAddresses(text)

/** Empty: no recipient, no subject, no file, and a text that is blank or only the signature. */
internal fun isEmptyDraft(form: ComposeForm, files: List<DraftFileEntity>, signature: String): Boolean {
    if (files.isNotEmpty()) return false
    if (form.to.text.isNotBlank() || form.cc.text.isNotBlank() || form.bcc.text.isNotBlank() || form.subject.text.isNotBlank()) return false
    val text = form.body.text.trim()
    return text.isEmpty() || (signature.isNotBlank() && text == signature.trim())
}
