package com.prudii.mail.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.BlockedTracker
import com.prudii.mail.rules.HtmlSanitizer
import com.prudii.mail.rules.LinkCheck
import com.prudii.mail.rules.LinkWarning
import com.prudii.mail.rules.MailFit
import com.prudii.mail.rules.ScamLevel
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val IMAGES = "images"
internal const val EXPANDED = "expanded"
internal const val SHOWN = "shown"

/** Thread entries that show before "Show more". */
internal const val THREAD_PAGE = 20

internal const val INLINE_HOST = "https://inline.prudii.invalid/"

sealed interface Body {
    data class Plain(val text: String) : Body

    /** [html] is clean; pictures by cid: point to [INLINE_HOST]. [remote] are the only outside addresses that may be loaded. [darkHtml] is the same for the dark look. */
    data class Html(val html: String, val remote: Set<String>, val inline: List<AttachmentInfo>, val darkHtml: String = html) : Body {
        override fun toString() = "Html(redacted)"
    }
}

sealed interface ReaderUi {
    data object Loading : ReaderUi

    /** Deleted or moved. */
    data object Gone : ReaderUi
    data class Shown(
        val mail: ReaderMail,
        val body: Body,
        val trackers: List<BlockedTracker>,
        /** Pictures that stay out until the user says so. */
        val heldBack: Int,
        val canLoadImages: Boolean,
        val linkTexts: Map<String, String>,
    ) : ReaderUi {
        override fun toString() = "Shown(redacted)"
    }
}

/** A link the user is asked about. */
data class LinkAsk(val url: String, val host: String, val warnings: List<LinkWarning>) {
    override fun toString() = "LinkAsk(redacted)"
}

sealed interface PartState {
    data class Loading(val bytes: Long) : PartState
    data class Done(val result: PartResult) : PartState
    data object NoApp : PartState

    /** An installer is never opened from a mail. */
    data object Blocked : PartState
}

enum class PartAction { OPEN, SHARE, SAVE, VIEW }

/** What the screen has to do with a loaded file. */
sealed interface ReaderEvent {
    data class SaveAs(val file: File, val name: String, val mime: String) : ReaderEvent
    data class ViewImage(val file: File, val name: String) : ReaderEvent
    data object NoLinkApp : ReaderEvent

    /** A `mailto:` link: the app writes it itself, in a draft of its own. */
    data class Write(val link: String) : ReaderEvent
}

/** A mail of the thread, or the open one. */
data class ThreadEntry(val row: MailRow, val open: Boolean)

class ReaderViewModel(
    private val host: ReaderHost,
    private val mailId: Long,
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val images = MutableStateFlow(saved.get<Boolean>(IMAGES) == true)
    private val offlineHint = MutableStateFlow(false)
    private val trusted = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<ReaderUi> = host.mail(mailId).flatMapLatest { mail ->
        if (mail == null) flowOf(null)
        else combine(host.remoteImagesAllowed(mail.accountId), images) { account, one -> mail to ((account || one) && mail.scamLevel != ScamLevel.WARNING) }
    }
        .map { pair -> pair?.let { build(it.first, it.second) } ?: ReaderUi.Gone }
        .flowOn(dispatcher)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderUi.Loading)

    /** Shown while the missing details of an old mail are fetched, or when that is not possible. */
    val offline: StateFlow<Boolean> = offlineHint

    private fun build(mail: ReaderMail, allowRemote: Boolean): ReaderUi.Shown {
        val html = mail.html
        if (html.isNullOrBlank()) return ReaderUi.Shown(mail, Body.Plain(mail.text), emptyList(), 0, false, emptyMap())
        val scan = HtmlSanitizer.scan(html, allowRemote)
        val fitted = MailFit.fit(scan.html)
        val shown = Body.Html(withInline(fitted.html, mail.inlineParts), scan.remoteImages, mail.inlineParts, withInline(fitted.darkHtml, mail.inlineParts))
        val canLoad = scan.heldBack > 0 && !allowRemote && mail.scamLevel != ScamLevel.WARNING
        return ReaderUi.Shown(mail, shown, scan.trackers, scan.heldBack, canLoad, LinkCheck.texts(scan.html))
    }

    /** The folders of the mail's account, for "Move to". */
    @OptIn(ExperimentalCoroutinesApi::class)
    val folders: StateFlow<List<com.prudii.mail.data.FolderRow>> = host.mail(mailId).map { it?.accountId }.distinctUntilChanged()
        .flatMapLatest { if (it == null) flowOf(emptyList()) else host.folders(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Opens the mail's thread: the others of it, oldest first, with this mail in its place; only the newest [shown] show. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val thread: StateFlow<List<ThreadEntry>> = host.thread(mailId).combine(host.mail(mailId)) { others, mail ->
        if (mail == null) emptyList()
        else (others.map { ThreadEntry(it, false) } + ThreadEntry(rowOf(mail), true)).sortedWith(compareBy({ it.row.receivedAt }, { it.row.id }))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val shown = MutableStateFlow(saved.get<Int>(SHOWN) ?: THREAD_PAGE)
    val threadShown: StateFlow<Int> = shown

    fun showMore() {
        shown.update { it + THREAD_PAGE }
        saved[SHOWN] = shown.value
    }

    private val open = MutableStateFlow(saved.get<LongArray>(EXPANDED)?.toSet().orEmpty())
    val expanded: StateFlow<Set<Long>> = open

    fun toggleEntry(id: Long) {
        open.update { if (id in it) it - id else it + id }
        saved[EXPANDED] = open.value.toLongArray()
    }

    /** The text of an entry of the thread; loaded only for those that are open. */
    fun textOf(id: Long): Flow<String?> = host.mail(id).map { it?.text }

    init {
        // Once: an old row is fetched in full, and the mail is checked again with what came.
        viewModelScope.launch {
            val first = host.mail(mailId).first()
            if (first != null && !first.complete) {
                offlineHint.value = !host.complete(mailId)
            }
            if (host.mail(mailId).first()?.html != null) host.recheck(mailId)
        }
    }

    fun loadImages() {
        saved[IMAGES] = true
        images.value = true
    }

    fun allowSender() {
        trusted.value = true
        viewModelScope.launch { host.allowSender(mailId) }
    }

    suspend fun fetchRemote(url: String): RemoteImage? = host.remoteImage(url)

    /** Called from the web view's own thread: a picture that came with the mail. */
    fun inlineStream(mailId: Long, part: AttachmentInfo): java.io.InputStream? = kotlinx.coroutines.runBlocking {
        (host.part(mailId, part) {} as? PartResult.Ready)?.file?.inputStream()
    }

    // ---- links

    private val asked = MutableStateFlow<LinkAsk?>(null)
    val linkAsk: StateFlow<LinkAsk?> = asked

    private val events = Channel<ReaderEvent>(Channel.BUFFERED)
    val event: Flow<ReaderEvent> = events.receiveAsFlow()

    /** A tap on a link. [text] is what the link says; the reader looks it up if it is null. */
    fun link(href: String, text: String?) {
        val scheme = href.substringBefore(':', "").lowercase()
        if (scheme == "mailto") {
            events.trySend(ReaderEvent.Write(href))
            return
        }
        if (scheme == "tel") return openOutside(href)
        if (scheme != "http" && scheme != "https") return
        val shownText = text ?: (ui.value as? ReaderUi.Shown)?.linkTexts?.get(href)
        val result = LinkCheck.check(href, shownText)
        if (result.safe) openOutside(if (host.stripTracking()) LinkCheck.stripTracking(href) else href)
        else asked.value = LinkAsk(href, result.host, result.warnings)
    }

    /** Opens the link of the sheet once, however often it is tapped. */
    fun confirmLink() {
        val ask = asked.getAndUpdate { null } ?: return
        openOutside(ask.url)
    }

    fun cancelLink() {
        asked.value = null
    }

    private fun openOutside(url: String) {
        if (!host.openLink(url)) events.trySend(ReaderEvent.NoLinkApp)
    }

    // ---- parts

    private val states = MutableStateFlow<Map<String, PartState>>(emptyMap())
    val parts: StateFlow<Map<String, PartState>> = states
    private val loads = HashMap<String, Job>()

    fun keyOf(part: AttachmentInfo) = part.part ?: part.name

    /** Loads the part and then does [action] with it. A second tap while it loads is ignored. */
    fun part(part: AttachmentInfo, action: PartAction) {
        val key = keyOf(part)
        if (action == PartAction.OPEN && isInstaller(part)) {
            states.update { it + (key to PartState.Blocked) }
            return
        }
        if (loads[key]?.isActive == true) return
        states.update { it + (key to PartState.Loading(0)) }
        loads[key] = viewModelScope.launch {
            val result = host.part(mailId, part) { bytes -> states.update { it + (key to PartState.Loading(bytes)) } }
            if (result !is PartResult.Ready) return@launch states.update { it + (key to PartState.Done(result)) }
            val name = host.shareName(part.name, part.mime, emptySet())
            when (action) {
                PartAction.OPEN -> {
                    val ok = host.open(result.file, name, part.mime)
                    states.update { it + (key to if (ok) PartState.Done(result) else PartState.NoApp) }
                }
                PartAction.SHARE -> {
                    host.share(result.file, name, part.mime)
                    states.update { it + (key to PartState.Done(result)) }
                }
                PartAction.SAVE -> {
                    events.trySend(ReaderEvent.SaveAs(result.file, name, part.mime))
                    states.update { it + (key to PartState.Done(result)) }
                }
                PartAction.VIEW -> {
                    events.trySend(ReaderEvent.ViewImage(result.file, name))
                    states.update { it + (key to PartState.Done(result)) }
                }
            }
        }
    }

    fun cancelPart(part: AttachmentInfo) {
        val key = keyOf(part)
        loads.remove(key)?.cancel()
        states.update { it - key }
    }

    /** The user leaves the mail. A turn of the screen does not call this. */
    fun leave() {
        loads.values.forEach { it.cancel() }
        loads.clear()
        states.value = emptyMap()
    }
}

internal fun isInstaller(part: AttachmentInfo) =
    part.name.trim().lowercase().endsWith(".apk") || part.mime.lowercase() == "application/vnd.android.package-archive"

internal fun isPicture(part: AttachmentInfo) = part.mime.lowercase() in PICTURES

private val PICTURES = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")

/** The address under which a mail's own picture is answered; the number counts the parts of the mail. */
internal fun inlineUrl(index: Int) = INLINE_HOST + index

/** `cid:` pictures point to the answer of the reader. */
internal fun withInline(html: String, inline: List<AttachmentInfo>): String {
    var out = html
    inline.forEachIndexed { i, part ->
        val id = part.contentId?.trim()?.removePrefix("<")?.removeSuffix(">")?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
        out = out.replace("cid:$id", inlineUrl(i), ignoreCase = true)
    }
    return out
}

private fun rowOf(m: ReaderMail) = MailRow(
    m.id, m.accountId, m.accountColor, m.fromName, m.fromAddress, m.subject, m.text.take(120), m.receivedAt, m.read, m.starred,
    m.attachments.isNotEmpty(), m.folderRole,
)

