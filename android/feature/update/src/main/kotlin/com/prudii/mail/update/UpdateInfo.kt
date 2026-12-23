package com.prudii.mail.update

import java.io.IOException
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class UpdateInfo(val versionCode: Int, val versionName: String, val url: String, val sha256: String, val notes: String)

/** Which hosts the update may come from, and over which scheme. The default is the only one the app uses. */
internal class HostPolicy(private val hosts: Set<String>, private val requireHttps: Boolean = true) {
    fun allows(url: HttpUrl): Boolean = url.host.lowercase(Locale.ROOT) in hosts && (!requireHttps || url.isHttps)

    fun allows(url: String): Boolean = url.toHttpUrlOrNull()?.let(::allows) ?: false

    companion object {
        val DEFAULT = HostPolicy(setOf("github.com", "objects.githubusercontent.com"))
    }
}

internal const val USER_AGENT = "Prudii-Android"

/**
 * A GET with only the standard headers and a fixed User-Agent. Redirects are followed by hand and every hop must pass
 * [policy] (null: no check).
 */
internal fun get(client: OkHttpClient, url: String, policy: HostPolicy?, hops: Int = 5): Response {
    val plain = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    var target = url
    repeat(hops + 1) {
        val parsed = target.toHttpUrlOrNull() ?: throw IOException("bad url")
        if (policy != null && !policy.allows(parsed)) throw IOException("host not allowed")
        val response = plain.newCall(Request.Builder().url(parsed).header("User-Agent", USER_AGENT).build()).execute()
        if (!response.isRedirect) return response
        val next = response.header("Location")
        response.close()
        target = next?.let { parsed.resolve(it)?.toString() } ?: throw IOException("bad redirect")
    }
    throw IOException("too many redirects")
}
