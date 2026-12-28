package com.prudii.mail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PowerManager
import androidx.core.content.FileProvider
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.ScamStore
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.reader.ReaderHost
import com.prudii.mail.reader.ReaderMail
import com.prudii.mail.reader.RemoteImage
import com.prudii.mail.reader.RemoteLoad
import com.prudii.mail.rules.PictureType
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.TrackerFilter
import com.prudii.mail.rules.parseAddresses
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private const val MAX_IMAGE = 10L shl 20
private const val MAX_REDIRECTS = 5

/**
 * Pictures only. A vector picture (SVG, like the Dependabot score badge) is fine here: the page shows it as an `<img>`
 * with scripts off and a policy that loads nothing else, so it can neither run code nor reach out.
 * Pages and documents are turned away before anything is read; a server that does not know its pictures (no type, a plain
 * byte stream) is heard, and the bytes decide ([pictureMime]).
 */
internal fun loadableImageType(mime: String): Boolean =
    mime.isEmpty() || mime.startsWith("image/") || mime == "application/octet-stream" || mime == "binary/octet-stream"

/** What the bytes are, as a type the reader knows; null: not a picture. */
internal fun pictureMime(bytes: ByteArray): String? = PictureType.sniff(bytes)?.let { type ->
    PictureType.mimeOf(type) ?: when (type) {
        "heic" -> "image/heic"
        "tiff" -> "image/tiff"
        else -> null
    }
}

/** Where a redirect leads, always with https (an http address is lifted); null for any other scheme or no address. */
internal fun redirectTarget(current: String, location: String): String? {
    if (location.isBlank()) return null
    val next = try { URL(URL(current), location.trim()).toString() } catch (_: Exception) { return null }
    return when {
        next.startsWith("https://", ignoreCase = true) -> next
        next.startsWith("http://", ignoreCase = true) -> "https://" + next.substring(7)
        else -> null
    }
}

/** To whom a mail went: the user or the first recipient, and how many others. */
private class Audience(val toMe: Boolean, val first: String, val more: Int)

/** Each address counts once; several of the user's [own] are one person. */
private fun audience(recipients: String, own: Set<String>): Audience {
    val all = parseAddresses(recipients).filter { it.address.isNotBlank() }.distinctBy { it.address.lowercase() }
    val others = all.filter { it.address.lowercase() !in own }
    val toMe = others.size < all.size
    val first = all.firstOrNull()?.let { it.name.ifBlank { it.address } }.orEmpty()
    return Audience(toMe, first, if (toMe) others.size else (others.size - 1).coerceAtLeast(0))
}

/** Connects the reader with the stored mails, the part cache and the other apps. */
internal class ReaderBridge(private val context: Context, private val sync: AppSync) : ReaderHost {
    private val progress = ConcurrentHashMap<String, (Long) -> Unit>()

    init {
        sync.parts.onProgress = { mailId, part, bytes -> progress[key(mailId, part)]?.invoke(bytes) }
    }

    private fun key(mailId: Long, part: AttachmentInfo) = "$mailId/${part.part ?: part.name}"

    override fun mail(id: Long): Flow<ReaderMail?> = sync.mail.repository.detail(id).map { row ->
        row?.let {
            val own = ownAddresses()
            val people = audience(it.recipients, own)
            ReaderMail(
                it.id, it.accountId, it.subject, it.fromName, it.fromAddress, it.recipients, it.receivedAt, it.read, it.starred, it.folder,
                it.text, it.html, it.attachments, it.inlineParts,
                runCatching { ScamLevel.valueOf((it.scamLevel ?: "none").uppercase()) }.getOrDefault(ScamLevel.NONE),
                ScamStore.reasonsOf(it.scamReasons), it.complete, it.accountColor, canReplyAll(it.id, own),
                people.toMe, people.first, people.more,
            )
        }
    }

    private suspend fun ownAddresses(): Set<String> =
        sync.states.first().accounts.flatMap { listOf(it.account.address, it.account.server.user) }.map { it.lowercase() }.toSet()

    /** Only when more than one other person is involved. */
    private suspend fun canReplyAll(id: Long, own: Set<String>): Boolean {
        val mail = sync.mail.db.mailDao().byId(id) ?: return false
        return com.prudii.mail.rules.canReplyAll(com.prudii.mail.rules.Recipient(mail.fromAddress, mail.fromName), mail.replyTo, listOf(mail.recipients), own)
    }

    override fun thread(id: Long): Flow<List<MailRow>> = sync.mail.repository.thread(id)

    // Off until the user allows them for the account (Settings > Privacy); a single mail can be asked for besides.
    override fun remoteImagesAllowed(accountId: String): Flow<Boolean> =
        sync.settings.changes.map { sync.settings.remoteImages(accountId) }.distinctUntilChanged()

    override fun stripTracking(): Boolean = sync.settings.stripTracking

    override suspend fun complete(mailId: Long): Boolean = sync.contentLoader.complete(mailId)
    override suspend fun refresh(mailId: Long): Boolean = sync.contentLoader.refresh(mailId).also {
        if (it) withContext(Dispatchers.IO) { sync.parts.markRefetched(mailId) }
    }
    override suspend fun refetched(mailId: Long): Boolean = withContext(Dispatchers.IO) { sync.parts.refetched(mailId) }
    override suspend fun recheck(mailId: Long) = sync.scamStore.recheck(mailId)
    override suspend fun allowSender(mailId: Long) = sync.scamStore.allowSender(mailId)

    override suspend fun part(mailId: Long, part: AttachmentInfo, onBytes: (Long) -> Unit): PartResult {
        val k = key(mailId, part)
        progress[k] = onBytes
        try {
            return withContext(Dispatchers.IO) { sync.parts.get(mailId, part) }
        } finally {
            // A later load of the same part has its own entry by now.
            progress.remove(k, onBytes)
        }
    }

    override suspend fun cachedPart(mailId: Long, part: AttachmentInfo): File? = withContext(Dispatchers.IO) { sync.parts.cached(mailId, part) }

    override fun unmetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    override suspend fun loadsFree(accountId: String): Boolean = withContext(Dispatchers.IO) {
        // A POP3 mail lies on the device whole; its parts are cut out of that file.
        sync.mail.db.accountDao().accounts().find { it.id == accountId }?.kind == com.prudii.mail.data.AccountKind.POP3
    } || (unmetered() && !powerSaving() && (!wifiOnly(accountId) || onWifi()))

    /** The user's choice "slower in power saving mode" (Settings > Battery) holds for what loads by itself too. */
    private fun powerSaving(): Boolean =
        sync.core.settings.slowerInPowerSave && context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    private suspend fun wifiOnly(accountId: String): Boolean = sync.states.first().accounts.find { it.account.id == accountId }?.account?.wifiOnly == true

    private fun onWifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /**
     * HTTPS only, no cookies and no referrer, at most 10 MB. A redirect to http is lifted to https, at most [MAX_REDIRECTS] are
     * followed, and every step is checked for a tracker: one is [RemoteLoad.Blocked], any other failure [RemoteLoad.Failed].
     */
    override suspend fun remoteImage(url: String, showTracked: Boolean): RemoteLoad = withContext(Dispatchers.IO) {
        var target = url
        repeat(MAX_REDIRECTS + 1) {
            if (!target.startsWith("https://", ignoreCase = true) || (!showTracked && TrackerFilter.isTracker(target))) return@withContext RemoteLoad.Blocked
            val connection = URL(target).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.useCaches = false
                connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                val code = connection.responseCode
                if (code in 300..399) {
                    target = redirectTarget(target, connection.getHeaderField("Location").orEmpty()) ?: return@withContext RemoteLoad.Blocked
                    return@repeat
                }
                if (code != 200) return@withContext RemoteLoad.Failed
                val declared = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                if (!loadableImageType(declared)) return@withContext RemoteLoad.Failed
                if (connection.contentLengthLong > MAX_IMAGE) return@withContext RemoteLoad.Failed
                val out = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_IMAGE) return@withContext RemoteLoad.Failed
                    }
                }
                val bytes = out.toByteArray()
                val mime = pictureMime(bytes) ?: return@withContext RemoteLoad.Failed
                return@withContext RemoteLoad.Loaded(RemoteImage(mime, bytes))
            } catch (_: Exception) {
                return@withContext RemoteLoad.Failed
            } finally {
                connection.disconnect()
            }
        }
        // Too many redirects.
        RemoteLoad.Failed
    }

    override fun folders(accountId: String): Flow<List<FolderRow>> =
        sync.mail.repository.folders().map { list -> list.filter { it.accountId == accountId } }

    override fun openLink(url: String): Boolean = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    override fun share(file: File, name: String, mime: String) {
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uriOf(file, name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(send, null))
    }

    override fun open(file: File, name: String, mime: String): Boolean =
        start(Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(file, name), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    override fun shareName(name: String, mime: String, taken: Set<String>): String = com.prudii.mail.shareName(name, mime, taken)

    /** A copy under its own name in a folder of its own, so the other app sees the file's name and not a number. */
    private fun uriOf(file: File, name: String): Uri {
        val dir = File(context.cacheDir, "export/${UUID.randomUUID()}").apply { mkdirs() }
        val copy = File(dir, name)
        file.copyTo(copy, overwrite = true)
        return FileProvider.getUriForFile(context, "${context.packageName}.export", copy)
    }

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
