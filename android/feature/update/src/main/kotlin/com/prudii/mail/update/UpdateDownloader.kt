package com.prudii.mail.update

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient

class UpdateException(val kind: Kind, cause: Throwable? = null) : Exception(kind.name, cause) {
    enum class Kind { NETWORK, OUT_OF_SPACE, STORAGE, TOO_LARGE, BAD_HASH }
}

internal const val APK_NAME = "prudii-update.apk"
private const val MAX_APK = 200L * 1024 * 1024

/** Loads the APK into [dir] (the cache). Only one file with a fixed name; the folder is emptied before every load. */
class UpdateDownloader internal constructor(
    private val client: OkHttpClient,
    private val dir: File,
    private val policy: HostPolicy,
    private val open: (File) -> OutputStream,
) {
    constructor(client: OkHttpClient, dir: File) : this(client, dir, HostPolicy.DEFAULT, { FileOutputStream(it) })

    /** Calls [progress] with (bytes so far, total or -1). Deletes the file on every failure and on cancel. */
    suspend fun download(info: UpdateInfo, progress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        val target = File(dir, APK_NAME)
        var call: Call? = null
        val watch = coroutineContext[Job]?.invokeOnCompletion { if (it != null) call?.cancel() }
        var ok = false
        try {
            if (!policy.allows(info.url)) throw UpdateException(UpdateException.Kind.NETWORK)
            val response = try {
                get(client, info.url, policy)
            } catch (e: IOException) {
                throw UpdateException(UpdateException.Kind.NETWORK, e)
            }
            response.use {
                if (!it.isSuccessful) throw UpdateException(UpdateException.Kind.NETWORK)
                val total = it.body.contentLength()
                if (total > MAX_APK) throw UpdateException(UpdateException.Kind.TOO_LARGE)
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                val buffer = ByteArray(16 * 1024)
                val input = it.body.byteStream()
                val output = try {
                    open(target)
                } catch (e: IOException) {
                    throw storage(e)
                }
                output.use { sink ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = try {
                            input.read(buffer)
                        } catch (e: IOException) {
                            throw UpdateException(UpdateException.Kind.NETWORK, e)
                        }
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK) throw UpdateException(UpdateException.Kind.TOO_LARGE)
                        digest.update(buffer, 0, n)
                        try {
                            sink.write(buffer, 0, n)
                        } catch (e: IOException) {
                            throw storage(e)
                        }
                        progress(done, total)
                    }
                }
                if (total >= 0 && done != total) throw UpdateException(UpdateException.Kind.NETWORK)
                if (!hex(digest.digest()).equals(info.sha256, ignoreCase = true)) throw UpdateException(UpdateException.Kind.BAD_HASH)
            }
            ok = true
            target
        } catch (e: CancellationException) {
            throw e
        } finally {
            watch?.dispose()
            if (!ok) target.delete()
        }
    }

    private fun storage(e: IOException) =
        UpdateException(if (e.message?.contains("space", ignoreCase = true) == true || e.message?.contains("ENOSPC") == true) UpdateException.Kind.OUT_OF_SPACE else UpdateException.Kind.STORAGE, e)
}

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

internal fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return hex(digest.digest())
}

/** What the system reads from an APK without installing it. */
internal class ArchiveInfo(val packageName: String, val versionCode: Long)

/** Checks a loaded file once more before it goes to the installer. */
class ApkVerifier internal constructor(
    private val packageName: String,
    private val archive: (File) -> ArchiveInfo?,
) {
    constructor(context: Context) : this(context.packageName, { file ->
        @Suppress("DEPRECATION")
        context.packageManager.getPackageArchiveInfo(file.path, 0)?.let { ArchiveInfo(it.packageName.orEmpty(), it.longVersionCode) }
    })

    /** True only if the hash matches, the app ID is ours and the version is higher than [installedVersionCode]. */
    fun verify(file: File, info: UpdateInfo, installedVersionCode: Long): Boolean {
        if (!file.isFile) return false
        return try {
            if (!sha256Of(file).equals(info.sha256, ignoreCase = true)) return false
            val found = archive(file) ?: return false
            found.packageName == packageName && found.versionCode > installedVersionCode
        } catch (_: IOException) {
            false
        }
    }
}
