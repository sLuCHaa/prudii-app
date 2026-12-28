package com.prudii.mail.reader

import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.ScamReason
import java.io.File
import kotlinx.coroutines.flow.Flow

/** Everything the reader shows of one mail. Never printed: it holds the mail. */
data class ReaderMail(
    val id: Long, val accountId: String, val subject: String, val fromName: String, val fromAddress: String, val recipients: String,
    val receivedAt: Long, val read: Boolean, val starred: Boolean, val folderRole: FolderRole,
    val text: String, val html: String?, val attachments: List<AttachmentInfo>, val inlineParts: List<AttachmentInfo>,
    val scamLevel: ScamLevel, val scamReasons: List<ScamReason>, val complete: Boolean,
    val accountColor: Int = 0,
    /** More than one other person is involved: "Reply all" makes sense. */
    val replyAll: Boolean = false,
    /** One of the user's own addresses is among the recipients. */
    val toMe: Boolean = false,
    /** Name or address of the first recipient; empty if the mail names nobody. */
    val firstRecipient: String = "",
    /** How many others there are besides the user or, if the user is not among them, besides the first. */
    val moreRecipients: Int = 0,
) {
    override fun toString() = "ReaderMail(redacted)"
}

class RemoteImage(val mime: String, val bytes: ByteArray) {
    override fun toString() = "RemoteImage(redacted)"
}

/** How the fetch of a picture from outside ended. */
sealed interface RemoteLoad {
    class Loaded(val image: RemoteImage) : RemoteLoad

    /** Refused on purpose (a tracker, also after a redirect, or no https): the page gets nothing. */
    data object Blocked : RemoteLoad

    /** Offline, gone, too large, no picture: the page gets a placeholder and may try again. */
    data object Failed : RemoteLoad
}

/** What the reader needs from the app. */
interface ReaderHost {
    /** Null: the mail is gone, or waits to be moved. */
    fun mail(id: Long): Flow<ReaderMail?>

    /** Older and newer mails of the same thread and account, oldest first, without the mail itself. */
    fun thread(id: Long): Flow<List<MailRow>>
    fun remoteImagesAllowed(accountId: String): Flow<Boolean>

    /** Whether tracking parameters are cut from a link before it is opened (Settings > Privacy). */
    fun stripTracking(): Boolean = true

    /** Fetches what a row from before schema 4 lacks. False: not possible now (offline or gone). */
    suspend fun complete(mailId: Long): Boolean

    /** Fetches the mail's HTML and parts once more, also for a row that is complete (an old row may lack pictures). False: not possible now. */
    suspend fun refresh(mailId: Long): Boolean = false

    /** Whether [refresh] has worked for this mail before: once is enough, a picture the mail does not hold stays missing. */
    suspend fun refetched(mailId: Long): Boolean = false

    /** Checks the mail again once its HTML is known (the link rule). */
    suspend fun recheck(mailId: Long)
    suspend fun part(mailId: Long, part: AttachmentInfo, onBytes: (Long) -> Unit): PartResult

    /** The file of a part that is on the device already. Null: it is not; nothing is loaded. */
    suspend fun cachedPart(mailId: Long, part: AttachmentInfo): File? = null

    /** Whether the network costs nothing by the amount: only then something loads without being asked for. */
    fun unmetered(): Boolean = false

    /** Whether loading a part of a mail of this account costs no data: the network is free, or the mail is on the device already. */
    suspend fun loadsFree(accountId: String): Boolean = unmetered()

    /** [showTracked]: the user chose to show tracker-looking addresses for this mail; the check for them is skipped, all else stays. */
    suspend fun remoteImage(url: String, showTracked: Boolean = false): RemoteLoad
    suspend fun allowSender(mailId: Long)
    fun folders(accountId: String): Flow<List<FolderRow>>

    /** False: no app for it. */
    fun openLink(url: String): Boolean
    fun share(file: File, name: String, mime: String)

    /** False: no app for it. */
    fun open(file: File, name: String, mime: String): Boolean

    /** A name that is safe to hand to another app. */
    fun shareName(name: String, mime: String, taken: Set<String>): String
}
