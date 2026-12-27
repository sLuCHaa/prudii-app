package com.prudii.mail.update

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient

class UpdateException(val kind: Kind, cause: Throwable? = null) : Exception(kind.name, cause) {
    enum class Kind { NETWORK, OUT_OF_SPACE, STORAGE, TOO_LARGE, BAD_HASH, OTHER_CERTIFICATE }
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
        var ok = false
        try {
            abortable { started -> load(info, target, started, progress) }
            ok = true
            target
        } finally {
            if (!ok) target.delete()
        }
    }

    private suspend fun load(info: UpdateInfo, target: File, started: (Call) -> Unit, progress: (Long, Long) -> Unit) {
        if (!policy.allows(info.url)) throw UpdateException(UpdateException.Kind.NETWORK)
        val response = try {
            get(client, info.url, policy, started = started)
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

/** What the system reads from an APK without installing it. [signers]: SHA-256 of its certificates, null if unknown. */
internal class ArchiveInfo(val packageName: String, val versionCode: Long, val signers: Set<String>? = null)

/** How a loaded file came out. */
enum class Verdict { OK, INVALID, OTHER_CERTIFICATE }

/** Checks a loaded file once more before it goes to the installer. */
class ApkVerifier internal constructor(
    private val packageName: String,
    /** The certificates of the installed app; null if they cannot be read (then they are not compared). */
    private val installedSigners: () -> Set<String>?,
    private val archive: (File) -> ArchiveInfo?,
) {
    internal constructor(packageName: String, archive: (File) -> ArchiveInfo?) : this(packageName, { null }, archive)

    constructor(context: Context) : this(
        context.packageName,
        { signersOf(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo) },
        { file ->
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                ?.let { ArchiveInfo(it.packageName.orEmpty(), it.longVersionCode, signersOf(it.signingInfo)) }
        },
    )

    fun verify(file: File, info: UpdateInfo, installedVersionCode: Long): Boolean = verdict(file, info, installedVersionCode) == Verdict.OK

    /**
     * OK only if the hash matches, the app ID is ours, the version is higher than [installedVersionCode] and the file is
     * signed with a certificate of the installed app (Android would refuse anything else with a message of its own).
     */
    fun verdict(file: File, info: UpdateInfo, installedVersionCode: Long): Verdict {
        if (!file.isFile) return Verdict.INVALID
        return try {
            if (!sha256Of(file).equals(info.sha256, ignoreCase = true)) return Verdict.INVALID
            val found = archive(file) ?: return Verdict.INVALID
            if (found.packageName != packageName || found.versionCode <= installedVersionCode) return Verdict.INVALID
            val installed = installedSigners()
            if (installed != null && (found.signers == null || found.signers.none { it in installed })) Verdict.OTHER_CERTIFICATE else Verdict.OK
        } catch (_: IOException) {
            Verdict.INVALID
        } catch (_: RuntimeException) {
            Verdict.INVALID
        }
    }
}

/** The certificates (with the older ones of a key rotation) as SHA-256 hex; null if the system names none. */
private fun signersOf(info: SigningInfo?): Set<String>? {
    if (info == null) return null
    val certificates = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
    return certificates?.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }?.toSet()
}
