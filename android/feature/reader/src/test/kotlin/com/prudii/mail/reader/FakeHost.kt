package com.prudii.mail.reader

import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.ScamReason
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

fun mail(
    id: Long = 1, html: String? = null, text: String = "Hallo Welt", level: ScamLevel = ScamLevel.NONE,
    reasons: List<ScamReason> = emptyList(), attachments: List<AttachmentInfo> = emptyList(), complete: Boolean = true,
    inline: List<AttachmentInfo> = emptyList(), receivedAt: Long = 1_000L * id,
) = ReaderMail(
    id, "a", "Betreff $id", "Anna", "anna@example.test", "ich@example.test", receivedAt, false, false, FolderRole.INBOX,
    text, html, attachments, inline, level, reasons, complete,
)

fun row(id: Long) = MailRow(id, "a", 0, "Bob", "bob@example.test", "Betreff $id", "Vorschau $id", 1_000L * id, true, false, false, FolderRole.INBOX)

fun attachment(name: String = "plan.pdf", mime: String = "application/pdf", bytes: Long = 1000, part: String? = "2") =
    AttachmentInfo(name, bytes, part, mime, null, "base64")

class FakeHost : ReaderHost {
    val mails = MutableStateFlow<Map<Long, ReaderMail>>(emptyMap())
    val others = MutableStateFlow<List<MailRow>>(emptyList())
    val imagesAllowed = MutableStateFlow(false)
    var completeResult = true
    var completeCalls = 0
    var recheckCalls = 0
    val allowed = mutableListOf<Long>()
    val opened = mutableListOf<String>()
    var linkApp = true
    var partResult: suspend () -> PartResult = { PartResult.Ready(File("x")) }
    val gate = CompletableDeferred<Unit>()
    var partCalls = 0
    val asked = mutableListOf<String>()
    val cached = mutableMapOf<String, File>()
    var free = false
    var onDevice = false
    val shared = mutableListOf<String>()
    var openApp = true
    var folderList = MutableStateFlow<List<FolderRow>>(emptyList())

    override fun mail(id: Long): Flow<ReaderMail?> = mails.map { it[id] }
    override fun thread(id: Long): Flow<List<MailRow>> = others
    override fun remoteImagesAllowed(accountId: String): Flow<Boolean> = imagesAllowed
    override suspend fun complete(mailId: Long): Boolean { completeCalls++; return completeResult }
    override suspend fun recheck(mailId: Long) { recheckCalls++ }
    override suspend fun part(mailId: Long, part: AttachmentInfo, onBytes: (Long) -> Unit): PartResult { partCalls++; asked += part.name; return partResult() }
    override suspend fun cachedPart(mailId: Long, part: AttachmentInfo): File? = cached[part.name]
    override fun unmetered() = free
    override suspend fun loadsFree(accountId: String) = onDevice || free
    val remoteAsked = mutableListOf<String>()
    var remoteLoad: (String) -> RemoteLoad = { RemoteLoad.Failed }
    var refreshCalls = 0
    var onRefresh: () -> Unit = {}
    val trackedAsked = mutableListOf<Boolean>()
    override suspend fun remoteImage(url: String, showTracked: Boolean): RemoteLoad { remoteAsked += url; trackedAsked += showTracked; return remoteLoad(url) }
    var refetchedBefore = false
    override suspend fun refetched(mailId: Long) = refetchedBefore
    override suspend fun refresh(mailId: Long): Boolean { refreshCalls++; refetchedBefore = true; onRefresh(); return true }
    override suspend fun allowSender(mailId: Long) { allowed += mailId }
    override fun folders(accountId: String): Flow<List<FolderRow>> = folderList
    override fun openLink(url: String): Boolean { opened += url; return linkApp }
    override fun share(file: File, name: String, mime: String) { shared += name }
    override fun open(file: File, name: String, mime: String): Boolean { opened += name; return openApp }
    override fun shareName(name: String, mime: String, taken: Set<String>) = name
}
