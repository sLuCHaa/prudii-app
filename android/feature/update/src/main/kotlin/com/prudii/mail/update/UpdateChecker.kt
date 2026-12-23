package com.prudii.mail.update

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import org.json.JSONException
import org.json.JSONObject

private const val MAX_MANIFEST = 64 * 1024
private const val MAX_NOTES = 4_000
private val SHA256 = Regex("[0-9a-fA-F]{64}")

/** Reads `android-latest.json`. It sends nothing about the user: a GET with a fixed User-Agent. */
class UpdateChecker internal constructor(
    private val client: OkHttpClient,
    private val url: String,
    private val currentVersionCode: Int,
    private val fetchPolicy: HostPolicy,
) {
    constructor(client: OkHttpClient, url: String, currentVersionCode: Int) :
        this(client, url, currentVersionCode, HostPolicy.DEFAULT)

    /** Null: nothing newer, or the answer cannot be read or trusted. */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val text = fetch() ?: return@withContext null
            parse(text)?.takeIf { it.versionCode > currentVersionCode }
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            null
        }
    }

    private suspend fun fetch(): String? {
        var call: Call? = null
        val watch = coroutineContext[Job]?.invokeOnCompletion { if (it != null) call?.cancel() }
        try {
            get(client, url, fetchPolicy).use { response ->
                if (!response.isSuccessful) return null
                val source = response.body.source()
                if (source.request(MAX_MANIFEST + 1L)) return null // more than 64 KiB
                return source.buffer.readUtf8()
            }
        } finally {
            watch?.dispose()
        }
    }

    private fun parse(text: String): UpdateInfo? = try {
        val json = JSONObject(text)
        val code = json.get("versionCode") as? Int ?: return null
        val name = json.getString("versionName")
        val apk = json.getString("url")
        val sha = json.getString("sha256")
        if (name.isBlank() || name.length > 64 || !HostPolicy.DEFAULT.allows(apk) || !SHA256.matches(sha)) return null
        UpdateInfo(code, name, apk, sha.lowercase(), json.optString("notes").take(MAX_NOTES))
    } catch (_: JSONException) {
        null
    }
}
