package com.prudii.mail.update

import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * What the manifest says. [size] is the APK size in bytes if the manifest names it; [notes] is the general text and
 * [notesByLanguage] the texts per language code ("de").
 */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val url: String,
    val sha256: String,
    val notes: String,
    val size: Long? = null,
    val notesByLanguage: Map<String, String> = emptyMap(),
) {
    /** The text in the language of the app, else the general one. */
    fun notesFor(language: String): String =
        notesByLanguage[language.lowercase(Locale.ROOT)]?.takeIf { it.isNotBlank() } ?: notes
}

/** Which hosts the update may come from, and over which scheme. The default is the only one the app uses. */
internal class HostPolicy(private val hosts: Set<String>, private val requireHttps: Boolean = true) {
    fun allows(url: HttpUrl): Boolean = url.host.lowercase(Locale.ROOT) in hosts && (!requireHttps || url.isHttps)

    fun allows(url: String): Boolean = url.toHttpUrlOrNull()?.let(::allows) ?: false

    companion object {
        val DEFAULT = HostPolicy(setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"))
    }
}

internal const val USER_AGENT = "Prudii-Android"

/**
 * A GET with only the standard headers and a fixed User-Agent. Redirects are followed by hand and every hop must pass
 * [policy] (null: no check). [started] gets the call of every hop before it runs.
 */
internal fun get(client: OkHttpClient, url: String, policy: HostPolicy?, hops: Int = 5, started: (Call) -> Unit = {}): Response {
    val plain = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    var target = url
    repeat(hops + 1) {
        val parsed = target.toHttpUrlOrNull() ?: throw IOException("bad url")
        if (policy != null && !policy.allows(parsed)) throw IOException("host not allowed")
        val call = plain.newCall(Request.Builder().url(parsed).header("User-Agent", USER_AGENT).build())
        started(call)
        val response = call.execute()
        if (!response.isRedirect) return response
        val next = response.header("Location")
        response.close()
        target = next?.let { parsed.resolve(it)?.toString() } ?: throw IOException("bad redirect")
    }
    throw IOException("too many redirects")
}

/** Runs [block], which hands over its calls; cancelling the coroutine aborts the call that is waiting or reading. */
internal suspend fun <T> abortable(block: suspend (started: (Call) -> Unit) -> T): T = coroutineScope {
    val current = AtomicReference<Call?>()
    val watch = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            current.get()?.cancel()
        }
    }
    try {
        block { call ->
            current.set(call)
            ensureActive()
        }
    } catch (e: Exception) {
        ensureActive() // an aborted call is no network error
        throw e
    } finally {
        watch.cancel()
    }
}
