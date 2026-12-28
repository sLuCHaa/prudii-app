package com.prudii.mail.reader

import android.annotation.SuppressLint
import android.content.Context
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
import com.prudii.mail.rules.PictureType
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

/** Below this nothing can be read any more; the rest is then reached with a finger. */
private const val SMALLEST = 0.4f

/** Wide blocks (tables) shrink at most to this; what is still wider scrolls inside its frame. */
private const val TABLE_FLOOR = 0.8f

/** How much of the mail is made smaller to fit the page. */
internal enum class Fit {
    /** As sent. */
    SENT,

    /** Only the outer tables, in their frames; the text beside them stays as it is. */
    TABLES,

    /** The whole page, text included. */
    WHOLE,
}

/** The zoom of the tables: as much as the page needs, but never below [TABLE_FLOOR]. */
internal fun tableZoom(width: Int, needed: Int): Float = (width.toFloat() / needed).coerceIn(TABLE_FLOOR, 1f)

/** The zoom of the whole page. */
internal fun wholeZoom(width: Int, needed: Int): Float = (width.toFloat() / needed).coerceIn(SMALLEST, 1f)

internal enum class Next { READY, TABLES, WHOLE }

/** What follows a measure: [wide] says the page is still wider than the view in [fit]; [whole] is the wish of the user. */
internal fun nextFit(fit: Fit, wide: Boolean, whole: Boolean): Next = when {
    fit == Fit.WHOLE -> Next.READY
    fit == Fit.SENT && !wide -> Next.READY
    whole || fit == Fit.TABLES && wide -> Next.WHOLE
    fit == Fit.SENT -> Next.TABLES
    else -> Next.READY
}

private const val CSP = "default-src 'none'; img-src https://inline.prudii.invalid data:; style-src 'unsafe-inline'"

/** The edge of the text in the page; the page itself is as wide as the screen. The same as [ReaderEdge]. */
private const val EDGE = 20

// The basics follow the desktop (ThreadView.tsx).
private const val BASE_CSS =
    "*,*::before,*::after{box-sizing:border-box}html,body{margin:0;padding:0;background:transparent}" +
        "html{-webkit-text-size-adjust:100%}" +
        "body{padding:0 ${EDGE}px;color:#1a1a1a;font-family:sans-serif;font-size:16px;line-height:1.55;overflow-wrap:break-word}" +
        "a{color:#2563eb}img{max-width:100%;height:auto}pre,code{white-space:pre-wrap;overflow-wrap:break-word;font-size:13px}" +
        "table{max-width:100%;border-collapse:collapse}" +
        "blockquote{margin:8px 0;padding-left:12px;border-left:3px solid #d1d5db;color:#6b7280}"

// After the mail, so it wins over the mail's own rules. A ground on the mail's body reaches the edge of the screen.
private const val END_CSS =
    "body{background:transparent!important}body>.${HtmlSanitizer.BODY_CLASS}{margin:0 -${EDGE}px!important;padding:0 ${EDGE}px!important;width:auto!important;max-width:none!important}" +
        "img{max-width:100%!important}" +
        ".${HtmlSanitizer.NOPIC_CLASS}{display:inline-block;max-width:100%;padding:6px 10px;border:1px dashed currentColor;border-radius:6px;" +
        "color:currentColor;opacity:.65;font-size:13px;line-height:1.3;overflow-wrap:anywhere}"

private fun zoomed(zoom: Float) = "%.3f".format(java.util.Locale.ROOT, zoom)

/** What [fit] adds after the mail: the tables shrink alone, in frames that reach the edges of the screen, or the whole body does. */
private fun fitCss(fit: Fit, zoom: Float): String = when (fit) {
    Fit.SENT -> ""
    Fit.TABLES -> ".${MailFit.WIDE}{overflow-x:auto;margin:0 -${EDGE}px;padding:0 ${EDGE}px}.${MailFit.WIDE}>table{zoom:${zoomed(zoom.coerceIn(TABLE_FLOOR, 1f))}}"
    Fit.WHOLE -> if (zoom < 1f) "body{zoom:${zoomed(zoom.coerceAtLeast(SMALLEST))}}" else ""
}

/** The page around a clean mail. Its ground is clear, so the app's own shines through; [ground] is that one if it is dark. */
internal fun page(html: String, ground: Color? = null, fit: Fit = Fit.SENT, zoom: Float = 1f): String =
    "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">" +
        "<style>$BASE_CSS${ground?.let(::darkCss).orEmpty()}</style></head><body>$html<style>$END_CSS${fitCss(fit, zoom)}</style></body></html>"

/** Only what the mail leaves open; its own colours were changed by [MailFit]. */
private fun darkCss(ground: Color): String {
    val hex = "%06x".format(java.util.Locale.ROOT, ground.toArgb() and 0xFFFFFF)
    return "html{${MailFit.GROUND}:#$hex}body{color:#e5e5e5}hr{opacity:.4}blockquote{border-left-color:#52525b}"
}

/** What the page gets for a picture that cannot be shown: a neutral box that works on a light and on a dark ground. */
private val PLACEHOLDER = (
    "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"96\" height=\"64\" viewBox=\"0 0 96 64\">" +
        "<rect x=\"1\" y=\"1\" width=\"94\" height=\"62\" rx=\"6\" fill=\"#808080\" fill-opacity=\".12\" stroke=\"#808080\" stroke-opacity=\".5\"/>" +
        "<circle cx=\"34\" cy=\"23\" r=\"6\" fill=\"#808080\" fill-opacity=\".5\"/>" +
        "<path d=\"M12 52l22-20 14 12 12-10 22 18z\" fill=\"#808080\" fill-opacity=\".5\"/></svg>"
    ).toByteArray()

/** The longest side of a HEIC picture after it was made smaller for the page. */
private const val HEIC_SIDE = 2048

/** A HEIC picture as JPEG, at most [HEIC_SIDE] on the long side; null if the device cannot read it. */
internal fun heicToJpeg(bytes: ByteArray): ByteArray? = try {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= HEIC_SIDE) sample *= 2
    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    bitmap?.let {
        val out = java.io.ByteArrayOutputStream()
        val ok = it.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        it.recycle()
        if (ok) out.toByteArray() else null
    }
} catch (_: Throwable) {
    null
}

/**
 * Answers every request of the page itself. Nothing else leaves the device: own pictures (`<n>`) come from [inline], outside
 * ones (`r<n>`) only through [remote] (which refuses what the user has not allowed), and every other address gets an empty answer.
 * A picture that cannot be shown gets a neutral placeholder, never a broken symbol; a background or a refused one gets nothing.
 */
class WebPolicy(
    private val inline: (Int) -> InputStream?,
    private val remote: suspend (Int) -> RemoteLoad,
    private val heic: (ByteArray) -> ByteArray? = ::heicToJpeg,
) {
    /** Counts the requests that came, for tests. */
    var requests = 0
        private set

    /**
     * The WebView asks for its own page too: [loadMail] hands it over as a data: address. That one must go through
     * (null = the WebView takes it itself); answering it with an error leaves the mail blank on newer WebViews.
     * Outside the main frame only a data: picture passes (the sanitizer made it safe); any other data: address is still refused.
     */
    fun intercept(url: String, mainFrame: Boolean): WebResourceResponse? = when {
        url.startsWith("data:", ignoreCase = true) && (mainFrame || url.startsWith("data:image/", ignoreCase = true)) -> null
        else -> answer(url)
    }

    fun answer(url: String): WebResourceResponse {
        requests++
        if (!url.startsWith(INLINE_HOST)) return empty()
        val rest = url.removePrefix(INLINE_HOST)
        val path = rest.substringBefore('?')
        val background = rest.substringAfter('?', "").split('&').contains("b")
        val outside = path.startsWith("r")
        val number = path.removePrefix("r").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull() ?: return empty()
        if (!outside) {
            val bytes = try { inline(number)?.use { it.readBytes() } } catch (_: Exception) { null }
            return if (bytes == null) failed(background) else picture(bytes, background)
        }
        return when (val load = try { runBlocking { remote(number) } } catch (_: Exception) { RemoteLoad.Failed }) {
            is RemoteLoad.Loaded -> picture(load.image.bytes, background)
            RemoteLoad.Blocked -> empty()
            RemoteLoad.Failed -> failed(background)
        }
    }

    /** What the bytes really are decides, not what the mail or the server says. */
    private fun picture(bytes: ByteArray, background: Boolean): WebResourceResponse {
        val type = PictureType.sniff(bytes) ?: return failed(background)
        if (type == "heic") {
            val jpeg = try { heic(bytes) } catch (_: Exception) { null } ?: return failed(background)
            return ok("image/jpeg", jpeg)
        }
        val mime = PictureType.mimeOf(type) ?: return failed(background)
        return ok(mime, bytes)
    }

    private fun ok(mime: String, bytes: ByteArray) = WebResourceResponse(mime, null, 200, "OK", emptyMap(), ByteArrayInputStream(bytes))

    private fun failed(background: Boolean) = if (background) empty() else ok("image/svg+xml", PLACEHOLDER)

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

/** The width of a page is only known some frames after it was committed; this long the view still reports the old one. */
private const val SETTLE_MS = 150L

/** A page that has not told by now that it is visible is measured anyway. */
private const val COMMIT_LIMIT_MS = 4_000L

/** A view that is not laid out yet is asked again this often, this many times. */
private const val LAYOUT_TRIES = 20

/**
 * Two fingers belong to the page (zoom), not to the list around it.
 *
 * The page is shown as sent first and measured. If it is wider than the view, the outer tables shrink in their frames
 * (not below 80 %); only if something is still too wide, or the user asks for it, the whole page gets smaller.
 */
private class PageView(context: Context) : WebView(context) {
    private var html = ""
    private var ground: Color? = null
    private var fit = Fit.SENT
    private var whole = false

    /** The width the page needs as sent, with both edges; 0 while it is not known or the mail fits. */
    private var needed = 0

    /** Counts the loads: a callback of an earlier load is of no interest. */
    private var load = 0
    private var committed = false
    private var tries = 0
    private val edge = (EDGE * resources.displayMetrics.density).roundToInt()
    private var touched = false
    var onWide: (Boolean) -> Unit = {}
    var onReady: () -> Unit = {}

    fun show(html: String, ground: Color?, whole: Boolean) {
        this.html = html
        this.ground = ground
        this.whole = whole
        needed = 0
        touched = false
        open(Fit.SENT)
    }

    /** The user's wish for the whole width; a page that was found too wide is loaded again with what was measured. */
    fun showWhole(whole: Boolean) {
        if (whole == this.whole) return
        this.whole = whole
        if (needed <= 0) return // Not measured yet: the measure takes the wish along.
        touched = false
        open(if (whole) Fit.WHOLE else Fit.TABLES)
    }

    private fun open(fit: Fit) {
        this.fit = fit
        committed = false
        tries = 0
        load++
        val zoom = when (fit) {
            Fit.SENT -> 1f
            Fit.TABLES -> tableZoom((width - 2 * edge).coerceAtLeast(1), needed - 2 * edge)
            Fit.WHOLE -> wholeZoom(width, needed)
        }
        loadDataWithBaseURL(INLINE_HOST, page(html, ground, fit, zoom), "text/html", "utf-8", null)
        // A page that never says it is visible must not stay unready for ever.
        val mine = load
        postDelayed({ if (mine == load) onCommitted() }, COMMIT_LIMIT_MS)
    }

    /** The page is on the screen. Measures once the view has caught up: [postVisualStateCallback], then a short while more. */
    fun onCommitted() {
        if (committed) return
        committed = true
        val mine = load
        postVisualStateCallback(mine.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (mine == load) postDelayed({ if (mine == load) measure(mine) }, SETTLE_MS)
            }
        })
    }

    private fun measure(mine: Int) {
        if (width <= 0) {
            if (++tries <= LAYOUT_TRIES) postDelayed({ if (mine == load) measure(mine) }, SETTLE_MS)
            return
        }
        val range = computeHorizontalScrollRange()
        val wide = range > width + 1
        if (fit == Fit.SENT) {
            // What is too wide starts after the left edge and runs over the right one.
            needed = if (wide) range + edge else 0
            onWide(wide)
        }
        // From the moment of two fingers on, the size is the user's.
        val next = if (touched) Next.READY else nextFit(fit, wide, whole)
        when (next) {
            Next.READY -> onReady()
            Next.TABLES -> open(Fit.TABLES)
            Next.WHOLE -> open(Fit.WHOLE)
        }
    }

    /** Whatever is still waiting for this view is of no interest any more. */
    override fun destroy() {
        load++
        super.destroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 1) {
            touched = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.onTouchEvent(event)
    }
}

internal fun newWeb(
    context: Context,
    policy: WebPolicy,
    onLink: (String) -> Unit,
    onBroken: () -> Unit,
    onWide: (Boolean) -> Unit = {},
    onReady: () -> Unit = {},
): WebView? = try {
    PageView(context).also { web ->
        web.onWide = onWide
        web.onReady = onReady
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

            // Not onPageFinished: that waits for slow pictures too.
            override fun onPageCommitVisible(view: WebView, url: String?) = (view as PageView).onCommitted()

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

internal fun loadMail(web: WebView, html: String, ground: Color? = null, whole: Boolean = false) {
    (web as PageView).show(html, ground, whole)
}

/** The wish of the user to see the whole width of a page that was found too wide. */
internal fun showWhole(web: WebView, whole: Boolean) = (web as PageView).showWhole(whole)

/**
 * The mail as a page. [onBroken] is called once if there is no WebView or it dies; the caller then shows the text.
 * [onWide] says, once per mail and before the page is ready, if the mail was wider than the screen and its tables had to shrink;
 * [whole] then shows the whole page smaller instead. [onReady] comes when the page is committed, visible and measured.
 */
@Composable
fun MailWeb(
    html: String,
    inline: (Int) -> InputStream?,
    remote: suspend (Int) -> RemoteLoad,
    onLink: (href: String, text: String?) -> Unit,
    onBroken: () -> Unit,
    modifier: Modifier = Modifier,
    /** The dark ground behind the page; null in the light look. */
    ground: Color? = null,
    whole: Boolean = false,
    onWide: (Boolean) -> Unit = {},
    onReady: () -> Unit = {},
) {
    val inlineNow by rememberUpdatedState(inline)
    val remoteNow by rememberUpdatedState(remote)
    val policy = remember { WebPolicy({ inlineNow(it) }, { remoteNow(it) }) }
    val link by rememberUpdatedState(onLink)
    val broken by rememberUpdatedState(onBroken)
    val wideNow by rememberUpdatedState(onWide)
    val readyNow by rememberUpdatedState(onReady)
    var told = remember { booleanArrayOf(false) }
    val tell = { if (!told[0]) { told[0] = true; broken() } }
    var failed = remember { booleanArrayOf(false) }
    val zoom = textZoomPercent(LocalAppearance.current.mailTextSize.percent, LocalConfiguration.current.fontScale)
    AndroidView(
        factory = { context ->
            newWeb(context, policy, { link(it, null) }, tell, { wideNow(it) }, { readyNow() }) ?: run { failed[0] = true; android.view.View(context) }
        },
        modifier = modifier,
        onRelease = { view -> (view as? WebView)?.destroy() },
        update = { view ->
            if (view is WebView && view.settings.textZoom != zoom) view.settings.textZoom = zoom
            val shown = html to ground
            if (view is WebView && view.tag != shown) {
                view.tag = shown
                loadMail(view, html, ground, whole)
            } else if (view is WebView) showWhole(view, whole)
        },
    )
    LaunchedEffect(Unit) { if (failed[0]) tell() }
}
