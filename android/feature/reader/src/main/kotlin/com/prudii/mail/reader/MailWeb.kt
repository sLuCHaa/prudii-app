package com.prudii.mail.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.prudii.mail.rules.HtmlSanitizer
import com.prudii.mail.rules.MailFit
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLConnection
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

/** Below this nothing can be read any more; the rest is then reached with a finger. */
private const val SMALLEST = 0.4f

private const val CSP = "default-src 'none'; img-src https: data:; style-src 'unsafe-inline'"

// The basics follow the desktop (ThreadView.tsx).
private const val BASE_CSS =
    "*,*::before,*::after{box-sizing:border-box}html,body{margin:0;padding:0;background:transparent}" +
        "html{-webkit-text-size-adjust:100%}" +
        "body{padding:12px;color:#1a1a1a;font-family:sans-serif;font-size:15px;line-height:1.6;overflow-wrap:break-word}" +
        "a{color:#2563eb}img{max-width:100%;height:auto}pre,code{white-space:pre-wrap;overflow-wrap:break-word;font-size:13px}" +
        "table{max-width:100%;border-collapse:collapse}" +
        "blockquote{margin:8px 0;padding-left:12px;border-left:3px solid #d1d5db;color:#6b7280}"

// After the mail, so it wins over the mail's own rules. A ground on the mail's body reaches the edge of the page.
private const val END_CSS =
    "body{background:transparent!important}body>.${HtmlSanitizer.BODY_CLASS}{margin:-12px!important;padding:12px!important;width:auto!important;max-width:none!important}" +
        "img{max-width:100%!important}"

/** The page around a clean mail. Its ground is clear, so the app's own shines through; [ground] is that one if it is dark. */
internal fun page(html: String, ground: Color? = null, zoom: Float = 1f): String =
    "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">" +
        "<style>$BASE_CSS${ground?.let(::darkCss).orEmpty()}</style></head><body>$html<style>$END_CSS${if (zoom < 1f) "body{zoom:$zoom}" else ""}</style></body></html>"

/** Only what the mail leaves open; its own colours were changed by [MailFit]. */
private fun darkCss(ground: Color): String {
    val hex = "%06x".format(java.util.Locale.ROOT, ground.toArgb() and 0xFFFFFF)
    return "html{${MailFit.GROUND}:#$hex}body{color:#e5e5e5}hr{opacity:.4}blockquote{border-left-color:#52525b}"
}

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

/** Two fingers belong to the page (zoom), not to the list around it. */
private class PageView(context: Context) : WebView(context) {
    private var html = ""
    private var ground: Color? = null
    private var loaded = false
    private var fitted = false

    fun show(html: String, ground: Color?) {
        this.html = html
        this.ground = ground
        loaded = false
        fitted = false
        load(1f)
    }

    private fun load(zoom: Float) = loadDataWithBaseURL(INLINE_HOST, page(html, ground, zoom), "text/html", "utf-8", null)

    fun onLoaded() {
        loaded = true
        invalidate()
    }

    /** The width of the page is only known some frames after it was loaded, and nothing reports it. */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (loaded && !fitted) post(::fit)
    }

    /**
     * A page that is still too wide (a table of many columns) is shown smaller as a whole, once. The WebView's own overview
     * does not do that while the page decides the height of the view.
     */
    private fun fit() {
        val wide = computeHorizontalScrollRange()
        if (!loaded || fitted || width <= 0 || wide <= width + 1) return
        fitted = true
        load((width.toFloat() / wide).coerceAtLeast(SMALLEST))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 1) {
            fitted = true // From here on the size is the user's.
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.onTouchEvent(event)
    }
}

internal fun newWeb(context: Context, policy: WebPolicy, onLink: (String) -> Unit, onBroken: () -> Unit): WebView? = try {
    PageView(context).also { web ->
        lockDown(web.settings)
        try {
            CookieManager.getInstance().apply { setAcceptCookie(false); setAcceptThirdPartyCookies(web, false) }
        } catch (_: Exception) {
            // No cookie store: nothing to switch off.
        }
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.overScrollMode = android.view.View.OVER_SCROLL_NEVER
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                policy.intercept(request.url.toString(), request.isForMainFrame)

            // The link is the user's to open; the page never goes to it.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture() || request.isRedirect.not()) onLink(request.url.toString())
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) = (view as PageView).onLoaded()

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

internal fun loadMail(web: WebView, html: String, ground: Color? = null) {
    (web as PageView).show(html, ground)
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
    /** The dark ground behind the page; null in the light look. */
    ground: Color? = null,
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
            val shown = html to ground
            if (view is WebView && view.tag != shown) {
                view.tag = shown
                loadMail(view, html, ground)
            }
        },
    )
    LaunchedEffect(Unit) { if (failed[0]) tell() }
}
