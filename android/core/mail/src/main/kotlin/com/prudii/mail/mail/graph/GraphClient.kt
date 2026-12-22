package com.prudii.mail.mail.graph

import android.content.Context
import android.annotation.SuppressLint
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One page of changes. The links are secrets of sorts: they stay out of [toString]. */
data class DeltaPage(
    val changedIds: List<String>,
    val removedIds: List<String>,
    val nextLink: String?,
    val deltaLink: String?,
) {
    override fun toString() = "DeltaPage(changed=${changedIds.size}, removed=${removedIds.size})"
}

/** Messages of these exceptions never hold URLs or tokens. */
sealed class GraphException(message: String) : IOException(message)

/** HTTP 401: the token was refused. */
class GraphLoginException : GraphException("graph login refused")

/** The delta link is too old: start again. */
class DeltaExpiredException : GraphException("graph delta expired")

/** HTTP 429, 503 or 504. */
class GraphBusyException(val retryAfterSeconds: Long?) : GraphException("graph busy")

class GraphUnavailableException(val trouble: ConnectionTrouble) : GraphException("graph unavailable: $trouble")

interface GraphClient {
    /** [deltaLink] may also be a next link; null starts a new round. */
    suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage
}

private const val GRAPH_BASE = "https://graph.microsoft.com"

class OkHttpGraphClient internal constructor(
    private val clock: () -> Long,
    baseUrl: String,
    configure: OkHttpClient.Builder.() -> Unit,
) : GraphClient {
    constructor(clock: () -> Long) : this(clock, GRAPH_BASE, {})

    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .apply(configure)
        .build()

    private fun String.toHttpUrl(): HttpUrl = toHttpUrlOrNull() ?: throw GraphUnavailableException(ConnectionTrouble.SERVER)

    private fun isGraph(url: HttpUrl) =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port

    override suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage {
        val url = if (deltaLink == null) {
            val since = Instant.ofEpochSecond(clock() / 1000).toString()
            base.newBuilder()
                .addEncodedPathSegments("v1.0/me/mailFolders/inbox/messages/delta")
                .addQueryParameter("changeType", "created")
                .addQueryParameter("\$select", "id")
                .addQueryParameter("\$filter", "receivedDateTime ge $since")
                .build()
        } else {
            deltaLink.toHttpUrlOrNull() ?: throw GraphUnavailableException(ConnectionTrouble.SERVER)
        }
        // The token must never leave graph.microsoft.com, not even by a link it hands out.
        if (!isGraph(url)) throw GraphUnavailableException(ConnectionTrouble.SERVER)
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        val response = try {
            execute(http.newCall(request))
        } catch (e: IOException) {
            throw GraphUnavailableException(e.trouble())
        }
        response.use { return read(it) }
    }

    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private fun read(response: Response): DeltaPage {
        val code = response.code
        val body = try {
            response.body.string()
        } catch (e: IOException) {
            throw GraphUnavailableException(e.trouble())
        }
        when {
            code == 401 -> throw GraphLoginException()
            code == 410 -> throw DeltaExpiredException()
            code == 429 || code == 503 || code == 504 ->
                throw GraphBusyException(response.header("Retry-After")?.trim()?.toLongOrNull())
            code in 400..499 && errorCode(body) == "syncStateNotFound" -> throw DeltaExpiredException()
            code != 200 -> throw GraphUnavailableException(ConnectionTrouble.SERVER)
        }
        return try {
            parse(JSONObject(body))
        } catch (_: JSONException) {
            // For example the login page of a wifi.
            throw GraphUnavailableException(ConnectionTrouble.SERVER)
        }
    }

    private fun errorCode(body: String) = try {
        JSONObject(body).optJSONObject("error")?.optString("code")
    } catch (_: JSONException) {
        null
    }

    private fun parse(json: JSONObject): DeltaPage {
        val changed = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val items = json.optJSONArray("value")
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val id = item.getString("id")
                if (item.has("@removed")) removed += id else changed += id
            }
        }
        return DeltaPage(
            changed,
            removed,
            json.optString("@odata.nextLink").ifEmpty { null },
            json.optString("@odata.deltaLink").ifEmpty { null },
        )
    }
}

/** Remembers where the last delta round ended. */
interface GraphStateStore {
    fun load(accountId: String): String?
    fun save(accountId: String, deltaLink: String)
    fun forget(accountId: String)
}

class PrefsGraphStateStore(context: Context) : GraphStateStore {
    private val prefs = context.getSharedPreferences("graph-state", Context.MODE_PRIVATE)

    override fun load(accountId: String): String? = prefs.getString(accountId, null)

    // commit, not apply: otherwise the same mails could count again after the process ended.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override fun save(accountId: String, deltaLink: String) {
        prefs.edit().putString(accountId, deltaLink).commit()
    }

    override fun forget(accountId: String) = prefs.edit().remove(accountId).apply()
}
