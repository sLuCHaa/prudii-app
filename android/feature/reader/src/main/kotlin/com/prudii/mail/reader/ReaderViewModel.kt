package com.prudii.mail.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.BackgroundWork
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.BlockedTracker
import com.prudii.mail.rules.HtmlSanitizer
import com.prudii.mail.rules.LinkCheck
import com.prudii.mail.rules.LinkWarning
import com.prudii.mail.rules.MailFit
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.TrackerType
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val IMAGES = "images"
internal const val TRACKED = "tracked"
internal const val EXPANDED = "expanded"
internal const val SHOWN = "shown"

/** Thread entries that show before "Show more". */
internal const val THREAD_PAGE = 20

internal const val INLINE_HOST = "https://inline.prudii.invalid/"

sealed interface Body {
    data class Plain(val text: String) : Body

    /**
     * [html] is clean; every picture points to [INLINE_HOST]: `<n>` is the n-th of [inline], `r<n>` the n-th of [remote]
     * (the only outside addresses that may be loaded). [darkHtml] is the same for the dark look.
     */
    data class Html(val html: String, val remote: List<String>, val inline: List<AttachmentInfo>, val darkHtml: String = html) : Body {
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
        /** Own pictures of the mail that are not in it (after the mail was fetched again): each stands as a box with its name. */
        val missing: Int = 0,
        /** Visible pictures held back for their tracker-looking address; the user may show them for this mail. */
        val heldTracked: Int = 0,
    ) : ReaderUi {
        override fun toString() = "Shown(redacted)"
    }
}

/** A link the user is asked about. */
data class LinkAsk(val url: String, val host: String, val warnings: List<LinkWarning>) {
    override fun toString() = "LinkAsk(redacted)"
}

sealed interface PartState {
    /** [quiet]: a picture that loads by itself; nobody asked for it, so nobody is told if it fails. */
    data class Loading(val bytes: Long, val quiet: Boolean = false) : PartState
    data class Done(val result: PartResult) : PartState
    data object NoApp : PartState

    /** An installer is never opened from a mail. */
    data object Blocked : PartState
}

enum class PartAction { OPEN, SHARE, SAVE, VIEW }

/** What the screen has to do with a loaded file. */
sealed interface ReaderEvent {
    data class SaveAs(val file: File, val name: String, val mime: String) : ReaderEvent

    /** The picture is there and can be shown large. */
    data class ViewImage(val part: AttachmentInfo) : ReaderEvent
    data object NoLinkApp : ReaderEvent

    /** A `mailto:` link: the app writes it itself, in a draft of its own. */
    data class Write(val link: String) : ReaderEvent
}

/** How far "Save all" is, and how it ended. */
data class SaveAll(val saved: Int, val total: Int, val running: Boolean)

/** A mail of the thread, or the open one. */
data class ThreadEntry(val row: MailRow, val open: Boolean)

class ReaderViewModel(
    private val host: ReaderHost,
    private val mailId: Long,
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val remoteLimit: Long = REMOTE_CACHE_LIMIT,
) : ViewModel() {
    private val images = MutableStateFlow(saved.get<Boolean>(IMAGES) == true)
    /** Per mail and off at first, like the desktop: only this mail shows its visible pictures from tracker-looking addresses. */
    private val tracked = MutableStateFlow(saved.get<Boolean>(TRACKED) == true)
    private val offlineHint = MutableStateFlow(false)
    private val trusted = MutableStateFlow(false)

    /** Counts the tries: the pictures of a new try have other addresses, so the page asks for them again. */
    private val attempt = MutableStateFlow(0)

    /** Counts the times the mail was fetched again, to build the page anew. */
    private val refetched = MutableStateFlow(0)

    /** 0: not asked, 1: the mail is being fetched again, 2: done. Once per opening. */
    private val refetch = java.util.concurrent.atomic.AtomicInteger(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<ReaderUi> = host.mail(mailId).flatMapLatest { mail ->
        if (mail == null) flowOf(null)
        else combine(host.remoteImagesAllowed(mail.accountId), images, attempt, refetched, tracked) { account, one, tries, _, shownTracked ->
            Build(mail, (account || one) && mail.scamLevel != ScamLevel.WARNING, tries, shownTracked && mail.scamLevel != ScamLevel.WARNING)
        }
    }
        .map { b -> b?.let { build(it.mail, it.allowRemote, it.tries, it.tracked) } ?: ReaderUi.Gone }
        .flowOn(dispatcher)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderUi.Loading)

    /** Shown while the missing details of an old mail are fetched, or when that is not possible. */
    val offline: StateFlow<Boolean> = offlineHint

    private class Build(val mail: ReaderMail, val allowRemote: Boolean, val tries: Int, val tracked: Boolean)

    private fun build(mail: ReaderMail, allowRemote: Boolean, tries: Int, showTracked: Boolean): ReaderUi.Shown {
        val html = mail.html
        if (html.isNullOrBlank()) return ReaderUi.Shown(mail, Body.Plain(mail.text), emptyList(), 0, false, emptyMap())
        val parts = mail.inlineParts + mail.attachments
        val pictures = MailPictures(parts, tries)
        val scan = HtmlSanitizer.scan(html, allowRemote, pictures, showTracked)
        val fitted = MailFit.fit(scan.html)
        val shown = Body.Html(fitted.html, pictures.remoteUrls, parts, fitted.darkHtml)
        val canLoad = scan.heldBack > 0 && !allowRemote && mail.scamLevel != ScamLevel.WARNING
        // A picture the mail names but does not hold may be one an old row lacks: the mail is fetched once more, then built again.
        // Once per mail, not per opening, and by itself only where data costs nothing; the button asks for it besides ([refetchNow]).
        if (scan.missing.isNotEmpty() && refetch.compareAndSet(0, 1)) {
            viewModelScope.launch {
                try {
                    if (!host.refetched(mailId) && host.loadsFree(mail.accountId)) host.refresh(mailId)
                } finally {
                    refetch.set(2)
                    refetched.update { it + 1 }
                }
            }
        }
        val missing = if (refetch.get() == 1) 0 else scan.missing.size
        val heldTracked = if (allowRemote) scan.trackers.count { it.type == TrackerType.TRACKING_DOMAIN } else 0
        return ReaderUi.Shown(mail, shown, scan.trackers, scan.heldBack, canLoad, LinkCheck.texts(scan.html), missing, heldTracked)
    }

    // ---- pictures that did not come

    private val lock = Any()
    private val failedRemote = HashSet<String>()
    private val failedOwn = HashSet<String>()
    private val failures = MutableStateFlow(0)

    /** How many pictures of the page could not be loaded and may be tried again. */
    val failed: StateFlow<Int> = failures

    private fun noteFailures() {
        failures.value = failedRemote.size + failedOwn.size
    }

    /** Pictures from outside that were loaded, newest last; what the page asks for again after a rebuild comes from here. */
    private val remoteMemory = LinkedHashMap<String, RemoteImage>(16, 0.75f, true)
    private var remoteBytes = 0L

    /** A new try for the pictures that failed: their files that cannot be read go, and the page asks for all of them anew. */
    fun retry() {
        synchronized(lock) {
            failedRemote.clear()
            for (key in failedOwn) {
                stored.value[key]?.delete()
                stored.update { it - key }
            }
            failedOwn.clear()
            noteFailures()
        }
        attempt.update { it + 1 }
    }

    private val refetching = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The user asks for the mail to be fetched again (pictures it lacks): also where data costs, and also if it was done before. */
    fun refetchNow() {
        if (!refetching.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                offlineHint.value = !host.refresh(mailId)
            } finally {
                refetching.set(false)
                refetched.update { it + 1 }
            }
        }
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

    /** Shows the visible pictures of this mail that come from tracker-looking addresses. Tiny and hidden ones stay out. */
    fun showTracked() {
        saved[TRACKED] = true
        tracked.value = true
    }

    fun allowSender() {
        trusted.value = true
        viewModelScope.launch { host.allowSender(mailId) }
    }

    /** A picture from outside: from memory if it was loaded before, else from the host. Only a failure is remembered as one; a blocked picture is no failure. */
    suspend fun fetchRemote(url: String): RemoteLoad {
        synchronized(lock) { remoteMemory[url] }?.let { return RemoteLoad.Loaded(it) }
        val load = host.remoteImage(url, tracked.value)
        synchronized(lock) {
            when (load) {
                is RemoteLoad.Loaded -> {
                    failedRemote -= url
                    remember(url, load.image)
                }
                RemoteLoad.Failed -> failedRemote += url
                RemoteLoad.Blocked -> failedRemote -= url
            }
            noteFailures()
        }
        return load
    }

    private fun remember(url: String, image: RemoteImage) {
        if (image.bytes.size > remoteLimit) return
        remoteMemory.remove(url)?.let { remoteBytes -= it.bytes.size }
        remoteMemory[url] = image
        remoteBytes += image.bytes.size
        val oldest = remoteMemory.entries.iterator()
        while (remoteBytes > remoteLimit && oldest.hasNext()) {
            val gone = oldest.next()
            remoteBytes -= gone.value.bytes.size
            oldest.remove()
        }
    }

    /** Called from the web view's own thread: a picture that came with the mail. */
    fun inlineStream(mailId: Long, part: AttachmentInfo): java.io.InputStream? {
        val stream = kotlinx.coroutines.runBlocking {
            (host.part(mailId, part) {} as? PartResult.Ready)?.file?.let { file -> runCatching { file.inputStream() }.getOrNull() }
        }
        synchronized(lock) {
            if (stream == null) failedOwn += keyOf(part) else failedOwn -= keyOf(part)
            noteFailures()
        }
        return stream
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
    private val stored = MutableStateFlow<Map<String, File>>(emptyMap())

    /** The parts that are on the device, as far as this mail has asked for them. */
    val files: StateFlow<Map<String, File>> = stored

    /** One running load. [wanted] is done when it ends; it may be asked for later than the load itself. */
    private class Load(var wanted: PartAction?, @Volatile var quiet: Boolean) {
        /** A load nobody asked for lets the account go to others first; [ask] ends that. */
        val background = BackgroundWork(quiet)
        var job: Job? = null
        var result: PartResult? = null

        @Volatile var live = true
    }

    private val loads = HashMap<String, Load>()

    fun keyOf(part: AttachmentInfo) = part.part ?: part.name

    /**
     * Loads the part and then does [action] with it. A second tap while it loads is ignored, but a load nobody has asked for yet
     * (a picture that loads by itself) takes the action over.
     */
    fun part(part: AttachmentInfo, action: PartAction) {
        val key = keyOf(part)
        if (action == PartAction.OPEN && isInstaller(part)) {
            states.update { it + (key to PartState.Blocked) }
            return
        }
        val running = running(key) ?: return useOrStart(part, action)
        if (running.wanted == null) {
            running.wanted = action
            ask(key, running)
        }
    }

    /** A part that is on the device is used as it is: no load, no ring that flashes up. */
    private fun useOrStart(part: AttachmentInfo, action: PartAction) {
        val key = keyOf(part)
        val file = stored.value[key]?.takeIf { it.isFile }
        if (file == null) start(part, action, quiet = false)
        else states.update { it + (key to finish(part, PartResult.Ready(file), action)) }
    }

    /** The viewer has come to this picture: loads it if it is not on the device. */
    fun need(part: AttachmentInfo) {
        val key = keyOf(part)
        val running = running(key)
        when {
            running != null -> ask(key, running)
            stored.value[key]?.isFile != true -> start(part, null, quiet = false)
        }
    }

    /** A picture that is on the device but can not be read: the file goes and is fetched again. */
    fun again(part: AttachmentInfo) {
        val key = keyOf(part)
        if (running(key) != null) return
        stored.value[key]?.delete()
        stored.update { it - key }
        start(part, null, quiet = false)
    }

    private fun running(key: String): Load? = loads[key]?.takeIf { it.live }

    /** Somebody waits for this load now. */
    private fun ask(key: String, load: Load) {
        load.quiet = false
        load.background.low = false
        states.update { all -> (all[key] as? PartState.Loading)?.let { all + (key to it.copy(quiet = false)) } ?: all }
    }

    private fun start(part: AttachmentInfo, action: PartAction?, quiet: Boolean): Load {
        val key = keyOf(part)
        val load = Load(action, quiet)
        loads[key] = load
        tried += key
        // The cache may have dropped it; the same file has to count as a new one when it is back.
        if (stored.value[key]?.isFile == false) stored.update { it - key }
        states.update { it + (key to PartState.Loading(0, quiet)) }
        load.job = viewModelScope.launch(load.background) {
            val result = host.part(mailId, part) { bytes ->
                states.update { if (load.live) it + (key to PartState.Loading(bytes, load.quiet)) else it }
            }
            load.live = false
            load.result = result
            if (result !is PartResult.Ready) {
                states.update { if (load.quiet) it - key else it + (key to PartState.Done(result)) }
                return@launch
            }
            stored.update { it + (key to result.file) }
            states.update { it + (key to finish(part, result, load.wanted)) }
        }
        return load
    }

    private fun finish(part: AttachmentInfo, result: PartResult.Ready, action: PartAction?): PartState {
        val name = host.shareName(part.name, part.mime, emptySet())
        when (action) {
            PartAction.OPEN -> if (!host.open(result.file, name, part.mime)) return PartState.NoApp
            PartAction.SHARE -> host.share(result.file, name, part.mime)
            PartAction.SAVE -> events.trySend(ReaderEvent.SaveAs(result.file, name, part.mime))
            PartAction.VIEW -> events.trySend(ReaderEvent.ViewImage(part))
            null -> Unit
        }
        return PartState.Done(result)
    }

    fun cancelPart(part: AttachmentInfo) {
        val key = keyOf(part)
        loads.remove(key)?.let { it.live = false; it.job?.cancel() }
        states.update { it - key }
    }

    // ---- pictures that load by themselves

    private var pictures: Job? = null

    /** What was loaded once, by itself or by a tap, does not start by itself again. */
    private val tried = HashSet<String>()

    /**
     * Called when the mail is open. Pictures that are on the device show at once; small ones are fetched, one at a time and after anything else the account has to do, only
     * where data costs nothing and never with a scam warning.
     */
    fun loadPictures() {
        if (pictures?.isActive == true) return
        pictures = viewModelScope.launch {
            val gate = Semaphore(PICTURES_AT_ONCE)
            host.mail(mailId).map { mail -> mail?.let { Triple(it.attachments.filter(::isPicture), it.scamLevel != ScamLevel.WARNING, it.accountId) } }
                .distinctUntilChanged()
                .collectLatest { found ->
                    val (all, allowed, account) = found ?: return@collectLatest
                    for (part in all) if (keyOf(part) !in stored.value) {
                        host.cachedPart(mailId, part)?.let { file -> stored.update { it + (keyOf(part) to file) } }
                    }
                    if (!allowed) return@collectLatest
                    coroutineScope {
                        for (part in all) if (part.part != null && part.bytes in 1..PICTURE_LIMIT) launch {
                            gate.withPermit {
                                val key = keyOf(part)
                                if (key in tried || key in stored.value || !host.loadsFree(account)) return@withPermit
                                val load = start(part, null, quiet = true)
                                // One that has begun counts until it ends, also if the mail changes meanwhile.
                                withContext(NonCancellable) { load.job?.join() }
                            }
                        }
                    }
                }
        }
    }

    // ---- all at once

    private var saving: Job? = null
    private val saves = MutableStateFlow<SaveAll?>(null)
    val saveAll: StateFlow<SaveAll?> = saves

    /** Loads every attachment and hands it to [write], one after the other, each under a name of its own. */
    fun saveAll(write: suspend (file: File, name: String, mime: String) -> Boolean) {
        if (saving?.isActive == true) return
        saving = viewModelScope.launch {
            val all = host.mail(mailId).first()?.attachments.orEmpty()
            val taken = HashSet<String>()
            var saved = 0
            for (part in all) {
                saves.value = SaveAll(saved, all.size, running = true)
                val key = keyOf(part)
                val load = running(key)?.also { ask(key, it) } ?: start(part, null, quiet = false)
                load.job?.join()
                val file = (load.result as? PartResult.Ready)?.file ?: continue
                val name = host.shareName(part.name, part.mime, taken)
                taken += name
                if (write(file, name, part.mime)) saved++
            }
            saves.value = SaveAll(saved, all.size, running = false)
        }
    }

    /** Copies a file to where the user wants it; goes on when the screen turns. */
    fun save(write: suspend () -> Unit) {
        viewModelScope.launch { write() }
    }

    /** The user leaves the mail. A turn of the screen does not call this. */
    fun leave() {
        pictures?.cancel()
        saving?.cancel()
        loads.values.forEach { it.live = false; it.job?.cancel() }
        loads.clear()
        tried.clear()
        states.value = emptyMap()
        stored.value = emptyMap()
        saves.value = null
    }
}

/** What the reader keeps of the pictures it loaded from outside, so a page built again does not fetch them again. */
internal const val REMOTE_CACHE_LIMIT = 16L * 1024 * 1024

/** Larger pictures wait for a tap; so do those whose size the server did not tell. */
internal const val PICTURE_LIMIT = 3_000_000L
private const val PICTURES_AT_ONCE = 1

internal fun isInstaller(part: AttachmentInfo) =
    part.name.trim().lowercase().endsWith(".apk") || part.mime.lowercase() == "application/vnd.android.package-archive"

internal fun isPicture(part: AttachmentInfo) = kindOf(part) == PartKind.PICTURE

/** The address under which a mail's own picture is answered; the number counts the parts of the mail. */
internal fun inlineUrl(index: Int) = INLINE_HOST + index

/** The address under which a picture from outside is answered; the number counts the addresses of the mail. */
internal fun remoteUrl(index: Int) = INLINE_HOST + "r" + index

private fun rowOf(m: ReaderMail) = MailRow(
    m.id, m.accountId, m.accountColor, m.fromName, m.fromAddress, m.subject, m.text.take(120), m.receivedAt, m.read, m.starred,
    m.attachments.isNotEmpty(), m.folderRole,
)

