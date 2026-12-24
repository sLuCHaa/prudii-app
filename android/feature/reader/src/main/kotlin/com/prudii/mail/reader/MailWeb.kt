package com.prudii.mail.reader

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.prudii.mail.ui.LocalAppearance
import androidx.compose.ui.viewinterop.AndroidView
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLConnection
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

private const val CSP = "default-src 'none'; img-src https:; style-src 'unsafe-inline'"

/** The page around a clean mail. Mails always have a light ground, so colours of the sender stay readable. */
internal fun page(html: String): String =
    "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">" +
        "<style>html{background:#fff;color:#18181b}body{margin:0;padding:12px;overflow-wrap:anywhere}img{max-width:100%;height:auto}" +
        "table{max-width:100%}</style></head><body>$html</body></html>"

/**
 * Answers every request of the page itself. Nothing else leaves the device: own pictures come from [inline],
 * outside ones only through [remote] (which refuses what the user has not allowed), and all the rest gets an empty answer.
 */
class WebPolicy(
    private val inline: (String) -> InputStream?,
    private val remote: suspend (String) -> RemoteImage?,
) {
    /** Counts the requests that came, for tests. */
    var requests = 0
        private set

    /**
     * The WebView asks for its own page too: [loadMail] hands it over as a data: address. That one must go through
     * (null = the WebView takes it itself); answering it with an error leaves the mail blank on newer WebViews.
     * Only the main frame gets this; a data: address inside the mail is still refused.
     */
    fun intercept(url: String, mainFrame: Boolean): WebResourceResponse? =
        if (mainFrame && url.startsWith("data:", ignoreCase = true)) null else answer(url)

    fun answer(url: String): WebResourceResponse {
        requests++
        if (url.startsWith(INLINE_HOST)) {
            val stream = try { inline(url.removePrefix(INLINE_HOST).substringBefore('?')) } catch (_: Exception) { null }
            if (stream != null) {
                val buffered = BufferedInputStream(stream)
                val mime = try { URLConnection.guessContentTypeFromStream(buffered) } catch (_: Exception) { null } ?: "image/png"
                return WebResourceResponse(mime, null, buffered)
            }
            return empty()
        }
        if (!url.startsWith("https://", ignoreCase = true)) return empty()
        val image = try { runBlocking { remote(url) } } catch (_: Exception) { null } ?: return empty()
        if (!image.mime.startsWith("image/")) return empty()
        return WebResourceResponse(image.mime, null, ByteArrayInputStream(image.bytes))
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
}

/** Everything that could reach beyond the mail is off. */
@SuppressLint("SetJavaScriptEnabled")
internal fun lockDown(settings: WebSettings) = with(settings) {
    javaScriptEnabled = false
    allowFileAccess = false
    allowContentAccess = false
    domStorageEnabled = false
    databaseEnabled = false
    javaScriptCanOpenWindowsAutomatically = false
    setSupportMultipleWindows(false)
    setGeolocationEnabled(false)
    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    cacheMode = WebSettings.LOAD_NO_CACHE
    loadsImagesAutomatically = true
    // Wide mails fit the screen; two fingers enlarge.
    useWideViewPort = true
    loadWithOverviewMode = true
    setSupportZoom(true)
    builtInZoomControls = true
    displayZoomControls = false
}

/** The size the user chose in the settings, times the font size of the system, as the WebView counts: 100 is normal. */
internal fun textZoomPercent(sizePercent: Int, fontScale: Float): Int =
    (sizePercent * fontScale).roundToInt().coerceIn(MIN_ZOOM, MAX_ZOOM)

private const val MIN_ZOOM = 50
private const val MAX_ZOOM = 400

internal fun newWeb(context: Context, policy: WebPolicy, onLink: (String) -> Unit, onBroken: () -> Unit): WebView? = try {
    WebView(context).also { web ->
        lockDown(web.settings)
        try {
            CookieManager.getInstance().apply { setAcceptCookie(false); setAcceptThirdPartyCookies(web, false) }
        } catch (_: Exception) {
            // No cookie store: nothing to switch off.
        }
        web.setBackgroundColor(0xFFFFFFFF.toInt())
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                policy.intercept(request.url.toString(), request.isForMainFrame)

            // The link is the user's to open; the page never goes to it.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture() || request.isRedirect.not()) onLink(request.url.toString())
                return true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                onBroken()
                return true
            }
        }
    }
} catch (_: Throwable) {
    // No WebView on the device (or it is being updated).
    null
}

internal fun loadMail(web: WebView, html: String) {
    web.loadDataWithBaseURL(INLINE_HOST, page(html), "text/html", "utf-8", null)
}

/** The mail as a page. [onBroken] is called once if there is no WebView or it dies; the caller then shows the text. */
@Composable
fun MailWeb(
    html: String,
    inline: (String) -> InputStream?,
    remote: suspend (String) -> RemoteImage?,
    onLink: (href: String, text: String?) -> Unit,
    onBroken: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inlineNow by rememberUpdatedState(inline)
    val remoteNow by rememberUpdatedState(remote)
    val policy = remember { WebPolicy({ inlineNow(it) }, { remoteNow(it) }) }
    val link by rememberUpdatedState(onLink)
    val broken by rememberUpdatedState(onBroken)
    var told = remember { booleanArrayOf(false) }
    val tell = { if (!told[0]) { told[0] = true; broken() } }
    var failed = remember { booleanArrayOf(false) }
    val zoom = textZoomPercent(LocalAppearance.current.mailTextSize.percent, LocalConfiguration.current.fontScale)
    AndroidView(
        factory = { context ->
            newWeb(context, policy, { link(it, null) }, tell) ?: run { failed[0] = true; android.view.View(context) }
        },
        modifier = modifier,
        onRelease = { view -> (view as? WebView)?.destroy() },
        update = { view ->
            if (view is WebView && view.settings.textZoom != zoom) view.settings.textZoom = zoom
            if (view is WebView && view.tag != html) {
                view.tag = html
                loadMail(view, html)
            }
        },
    )
    LaunchedEffect(Unit) { if (failed[0]) tell() }
}
