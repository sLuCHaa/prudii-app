package com.prudii.mail.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private const val MAX_MANIFEST = 64 * 1024

/** What one look at the manifest came to. */
sealed interface CheckResult {
    data class Newer(val info: UpdateInfo) : CheckResult
    data object UpToDate : CheckResult

    /** The answer could not be had or trusted: this is not "up to date". */
    data object Unreachable : CheckResult
}

/** Reads `android-latest.json`. It sends nothing about the user: a GET with a fixed User-Agent. */
class UpdateChecker internal constructor(
    private val client: OkHttpClient,
    private val url: String,
    private val currentVersionCode: Int,
    private val fetchPolicy: HostPolicy,
) {
    constructor(client: OkHttpClient, url: String, currentVersionCode: Int) :
        this(client, url, currentVersionCode, HostPolicy.DEFAULT)

    /** [CheckResult.Unreachable]: no network, a status other than 200, or an answer that cannot be read or trusted. */
    suspend fun check(): CheckResult = withContext(Dispatchers.IO) {
        try {
            val text = fetch() ?: return@withContext CheckResult.Unreachable
            val info = parseManifest(text) ?: return@withContext CheckResult.Unreachable
            if (info.versionCode > currentVersionCode) CheckResult.Newer(info) else CheckResult.UpToDate
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            CheckResult.Unreachable
        }
    }

    private suspend fun fetch(): String? = abortable { started ->
        get(client, url, fetchPolicy, started = started).use { response ->
            val source = response.body.source()
            when {
                response.code != 200 -> null
                source.request(MAX_MANIFEST + 1L) -> null // more than 64 KiB
                else -> source.buffer.readUtf8()
            }
        }
    }
}
