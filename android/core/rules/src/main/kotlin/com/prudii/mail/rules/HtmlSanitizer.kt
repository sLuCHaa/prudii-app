package com.prudii.mail.rules

import java.util.Collections
import java.util.IdentityHashMap
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.DocumentType
import org.jsoup.nodes.XmlDeclaration
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

enum class TrackerType { PIXEL, TRACKING_DOMAIN, HIDDEN }

data class BlockedTracker(val type: TrackerType, val domain: String, val company: String?) {
    override fun toString(): String = "BlockedTracker($type, …(redacted))"
}

data class CleanMail(
    val html: String,
    val trackers: List<BlockedTracker>,
    /** Remote pictures that are no trackers and were held back. */
    val heldBack: Int,
    /** The only remote addresses the reader may load. Empty if allowRemoteImages was false. */
    val remoteImages: Set<String>,
    /** Own pictures that could not be found in the mail: the name shown in the placeholder (may be empty). */
    val missing: List<String> = emptyList(),
) {
    override fun toString(): String = "CleanMail(…(redacted))"
}

/** Where the reader finds the pictures: addresses it answers itself. */
interface PictureSource {
    /** The address of a picture of the mail itself (`cid:`, `blob:`, relative …), or null if the mail has none that fits. */
    fun own(ref: String, alt: String, background: Boolean): String?

    /** The address the reader uses for an allowed remote picture. */
    fun remote(url: String, background: Boolean): String
}

/**
 * Cleans the HTML of a mail for the reader (a WebView without JavaScript).
 * Allowed elements and attributes follow `sanitizeEmailHtml` in `src/lib/sanitize.ts`.
 * Tracking pictures never get through, whatever the setting.
 */
object HtmlSanitizer {
    /** Parts are stored with at most 512 KB; anything longer is cut. */
    private const val MAX_CHARS = 512 * 1024

    private val ALLOWED_TAGS = setOf(
        "div", "span", "p", "br", "hr", "b", "i", "u", "s", "em", "strong", "small", "sub", "sup", "mark",
        "del", "ins", "abbr", "cite", "code", "pre", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6",
        "ul", "ol", "li", "dl", "dt", "dd",
        "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption", "colgroup", "col",
        "img", "picture", "figure", "figcaption", "a",
        "center", "section", "article", "header", "footer", "nav", "main", "aside",
        "style", "font", "wbr", "details", "summary",
    )

    /** Removed with everything inside. Other unknown elements are only unwrapped (their text stays). */
    private val DROPPED_TAGS = setOf(
        "script", "iframe", "object", "embed", "applet", "noscript", "template", "svg", "math", "frame", "frameset", "title", "head",
        "audio", "video", "canvas", "input", "textarea", "select", "option", "datalist", "output", "meta", "link", "base",
        "param", "track", "source", "xml", "noembed", "noframes", "plaintext", "xmp",
    )

    private val ALLOWED_ATTRS = setOf(
        "class", "id", "style", "dir", "lang", "title", "href", "alt", "width", "height",
        "colspan", "rowspan", "cellpadding", "cellspacing", "border", "align", "valign", "bgcolor", "background",
        "color", "face", "size", "src", "type", "nowrap", "start",
    )

    private val DATA_IMAGE = Regex("^data:image/(png|jpe?g|gif|webp|bmp|avif|x-icon|vnd\\.microsoft\\.icon);", RegexOption.IGNORE_CASE)
    private val CSS_URL = Regex("url\\s*\\(\\s*(?:\"([^\"]*)\"|'([^']*)'|([^)]*?))\\s*\\)", RegexOption.IGNORE_CASE)
    private val IMAGE_SET = Regex("(?:-webkit-)?image-set\\s*\\((?:[^()]|\\([^()]*\\))*\\)", RegexOption.IGNORE_CASE)
    private val CSS_IMPORT = Regex("@import\\b[^;{}]*(?:;|$)", RegexOption.IGNORE_CASE)
    private val CSS_COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
    private val CSS_ESCAPE = Regex("\\\\(?:([0-9a-fA-F]{1,6})\\s?|([^\\n]))")
    private val BAD_CSS = Regex("(?:expression\\s*\\(|-moz-binding\\s*:|behavior\\s*:\\s*url\\s*\\(\\s*['\"]?(?!#))", RegexOption.IGNORE_CASE)
    private val PIXEL_STYLE_W = Regex("width\\s*:\\s*[01](px)?\\b")
    private val PIXEL_STYLE_H = Regex("height\\s*:\\s*[01](px)?\\b")
    private val HIDDEN_STYLE = Regex("display\\s*:\\s*none|visibility\\s*:\\s*hidden|opacity\\s*:\\s*0\\b")

    private val PLAIN_COLOUR = Regex("#?\\w{3,20}")

    /** The box that stands for the `<body>` of the mail. */
    const val BODY_CLASS = "prudii-body"

    /** The class of the box that stands for a picture that could not be shown. */
    const val NOPIC_CLASS = "prudii-nopic"

    private val DATA_IMG = Regex("^data:image/(png|jpeg|gif|webp|bmp|avif|x-icon|svg\\+xml);base64,", RegexOption.IGNORE_CASE)
    private val OPEN_IMG = Regex("<img(?:[\\s/][^>]*)?$", RegexOption.IGNORE_CASE)
    private val IMAGE_SET_FIRST = Regex("url\\s*\\(\\s*(?:\"([^\"]*)\"|'([^']*)'|([^)\\s]*))|\"([^\"]*)\"|'([^']*)'", RegexOption.IGNORE_CASE)

    fun clean(html: String, allowRemoteImages: Boolean): String = scan(html, allowRemoteImages).html

    /**
     * [showTracked] lets visible pictures from tracker-looking addresses through, like the desktop's `showTrackedImages`. Tiny and hidden
     * pictures stay out whatever it says.
     */
    fun scan(html: String, allowRemoteImages: Boolean, pictures: PictureSource? = null, showTracked: Boolean = false): CleanMail {
        val state = State(allowRemoteImages, pictures, showTracked)
        val input = if (html.length > MAX_CHARS) html.substring(0, MAX_CHARS) else html
        val body = Jsoup.parseBodyFragment(input).also { it.outputSettings().prettyPrint(false) }.body()
        keepBody(input, body)
        pictureCandidates(body)

        val comments = ArrayList<Node>()
        NodeTraversor.traverse(NodeVisitor { node, _ -> if (node is Comment || node is DocumentType || node is XmlDeclaration) comments += node }, body)
        comments.forEach { it.remove() }

        val dead: MutableSet<Element> = Collections.newSetFromMap(IdentityHashMap())
        for (el in body.getAllElements()) {
            if (el === body) continue
            val parent = el.parent()
            if (parent != null && parent in dead) {
                dead.add(el)
                continue
            }
            val tag = el.normalName()
            when {
                tag in DROPPED_TAGS -> {
                    dead.add(el)
                    el.remove()
                }
                tag !in ALLOWED_TAGS -> el.unwrap()
                tag == "style" -> styleElement(el, state)
                else -> {
                    if (tag == "img" && imageElement(el, state)) {
                        dead.add(el)
                    } else {
                        attributes(el, state)
                        if (tag == "img" && finishImage(el, state)) dead.add(el)
                    }
                }
            }
        }
        if (pictures != null && OPEN_IMG.containsMatchIn(input)) {
            body.appendChild(placeholder(""))
            state.missing += ""
        }
        return CleanMail(body.html(), state.trackers, state.heldBack, state.remoteImages, state.missing)
    }

    /** An image without `src` takes its first candidate from `srcset` or from a `<source>` of its `<picture>`; it then goes through the same checks. */
    private fun pictureCandidates(body: Element) {
        for (img in body.select("img")) {
            if (img.attr("src").isNotBlank()) continue
            var candidate = firstCandidate(img.attr("srcset"))
            if (candidate == null) {
                val picture = img.parent()?.takeIf { it.normalName() == "picture" }
                candidate = picture?.children()?.filter { it.normalName() == "source" }?.firstNotNullOfOrNull { firstCandidate(it.attr("srcset")) }
            }
            if (candidate != null) img.attr("src", candidate)
        }
    }

    private fun firstCandidate(srcset: String): String? = srcset.trim().split(Regex("\\s+")).firstOrNull()?.trimEnd(',')?.takeIf { it.isNotEmpty() }

    private fun placeholder(name: String): Element = Element("span").addClass(NOPIC_CLASS).also { if (name.isNotBlank()) it.text(name.trim()) }

    /** The ground and text colour of the mail often stand on its `<body>`, which a fragment loses: a box of our own carries them. */
    private fun keepBody(input: String, body: Element) {
        if (!input.contains("<body", ignoreCase = true)) return
        val from = Jsoup.parse(input).body()
        val style = buildString {
            from.attr("bgcolor").trim().takeIf { PLAIN_COLOUR.matches(it) }?.let { append("background-color:$it;") }
            from.attr("text").trim().takeIf { PLAIN_COLOUR.matches(it) }?.let { append("color:$it;") }
            append(from.attr("style").trim())
        }
        if (style.isEmpty()) return
        val box = Element("div").addClass(BODY_CLASS).attr("style", style)
        body.childNodes().toList().forEach { box.appendChild(it) }
        body.appendChild(box)
    }

    private class State(val allowRemote: Boolean, val pictures: PictureSource?, val showTracked: Boolean) {
        val missing = ArrayList<String>()
        val trackers = ArrayList<BlockedTracker>()
        var heldBack = 0
        val remoteImages = LinkedHashSet<String>()
    }

    /** Characters browsers ignore inside a scheme. */
    private fun squeeze(value: String, keepSpaces: Boolean = false) =
        value.filter { (it.code > 0x20 || (keepSpaces && it == ' ')) && it.code != 0x7f }

    private fun schemeOf(squeezed: String): String? {
        val colon = squeezed.indexOf(':')
        if (colon <= 0) return null
        val head = squeezed.substring(0, colon)
        if (head.any { it == '/' || it == '?' || it == '#' }) return null
        return head.lowercase()
    }

    private fun isRemote(squeezed: String): Boolean {
        val s = squeezed.lowercase()
        return s.startsWith("http://") || s.startsWith("https://") || s.startsWith("//")
    }

    private fun toHttps(squeezed: String): String = when {
        squeezed.startsWith("//") -> "https:$squeezed"
        squeezed.startsWith("http://", ignoreCase = true) -> "https://" + squeezed.substring(7)
        else -> squeezed
    }

    private fun trackerNote(state: State, type: TrackerType, host: String) {
        state.trackers += BlockedTracker(type, host, TrackerFilter.companyOf(host))
    }

    /** Handles a remote address of a picture; returns the address the reader may load, or null if none. */
    private fun remotePicture(raw: String, state: State, countTracker: Boolean = true): String? {
        val url = PictureUrl.ascii(toHttps(squeeze(raw, keepSpaces = true)))
        val host = TrackerFilter.hostOf(url)
        if (host.isEmpty() || host.any { !(it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') }) return null
        if (!state.showTracked && (TrackerFilter.isTrackerHost(host) || TrackerFilter.isTrackerHost(TrackerFilter.hostOf(toHttps(squeeze(raw)))))) {
            if (countTracker) trackerNote(state, TrackerType.TRACKING_DOMAIN, host)
            return null
        }
        if (!state.allowRemote) {
            state.heldBack++
            return null
        }
        state.remoteImages += url
        return url
    }

    /** Returns true if the picture is gone (removed or replaced) and needs no more handling. */
    private fun imageElement(img: Element, state: State): Boolean {
        img.removeAttr("srcset")
        img.removeAttr("sizes")
        val raw = img.attr("src")
        val src = squeeze(raw)
        val alt = img.attr("alt")
        if (isRemote(src)) {
            val host = TrackerFilter.hostOf(src)
            val type = when {
                isPixel(img) -> TrackerType.PIXEL
                isHidden(img) -> TrackerType.HIDDEN
                !state.showTracked && TrackerFilter.isTrackerHost(host) -> TrackerType.TRACKING_DOMAIN
                else -> null
            }
            if (type != null) {
                trackerNote(state, type, host)
                img.remove()
                return true
            }
            // A part of the mail itself whose Content-Location is exactly this address is shown from the mail, not fetched.
            state.pictures?.own(raw.trim(), alt, false)?.let {
                img.attr("src", it)
                return false
            }
            val allowed = remotePicture(raw, state, countTracker = false)
            if (allowed != null) {
                img.attr("src", state.pictures?.remote(allowed, false) ?: allowed)
                return false
            }
            img.removeAttr("src")
            return false
        }
        val pictures = state.pictures ?: return dataPicture(img, raw, state)
        if (src.isEmpty()) return false
        val scheme = schemeOf(src)
        if (scheme == "data") return dataPicture(img, raw, state)
        val own = pictures.own(raw.trim(), alt, false)
        if (own != null) {
            img.attr("src", own)
            return false
        }
        unresolved(img, state, alt.ifBlank { nameOf(raw) })
        return true
    }

    private fun nameOf(ref: String): String {
        val last = ref.trim().substringBefore('#').substringBefore('?').substringAfterLast('/')
        return if (last.contains('.') && last.length < 120) last.substringBefore('@') else ""
    }

    /** A picture the mail should show but cannot: a box with its name, or nothing if it is tiny or hidden. */
    private fun unresolved(img: Element, state: State, name: String) {
        if (isPixel(img) || isHidden(img)) {
            img.remove()
            return
        }
        state.missing += name
        img.replaceWith(placeholder(name))
    }

    /** `data:` on a picture: the real type decides; what cannot be shown becomes a placeholder (or its alt text). */
    private fun dataPicture(img: Element, raw: String, state: State): Boolean {
        val src = raw.trim()
        if (schemeOf(squeeze(src)) != "data") return false
        val comma = src.indexOf(',')
        if (!src.startsWith("data:image/", ignoreCase = true) || comma < 0) {
            img.removeAttr("src")
            return false
        }
        val header = src.substring(0, comma).lowercase()
        val payload = src.substring(comma + 1)
        val bytes = try {
            if (header.contains(";base64")) java.util.Base64.getMimeDecoder().decode(payload)
            else percentBytes(payload)
        } catch (_: IllegalArgumentException) {
            null
        }
        val mime = bytes?.let { PictureType.sniff(it) }?.let { PictureType.mimeOf(it) }
        if (bytes == null || mime == null) {
            if (state.pictures != null) {
                unresolved(img, state, img.attr("alt"))
                return true
            }
            img.removeAttr("src")
            return false
        }
        img.attr("src", "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(bytes))
        return false
    }

    private fun percentBytes(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val code = if (c == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (code != null) {
                out.write(code)
                i += 3
            } else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return out.toByteArray()
    }

    /** After the attributes are clean: a picture without a usable `src` has no broken symbol to show. Returns true if the element is gone. */
    private fun finishImage(img: Element, state: State): Boolean {
        val alt = img.attr("alt")
        if (img.attr("src").isEmpty()) {
            if (state.pictures != null) {
                if (alt.isBlank() || isPixel(img) || isHidden(img)) img.remove() else img.replaceWith(placeholder(alt))
            } else if (alt.isBlank()) {
                img.remove()
            } else {
                img.replaceWith(org.jsoup.nodes.TextNode(alt))
            }
            return true
        }
        if (state.pictures != null) {
            if (alt.isNotEmpty()) img.attr("aria-label", alt)
            img.attr("alt", "")
        }
        return false
    }

    private fun isPixel(img: Element): Boolean {
        val w = leadingInt(img.attr("width"))
        val h = leadingInt(img.attr("height"))
        if (img.hasAttr("width") && img.hasAttr("height") && w != null && h != null && w <= 1 && h <= 1) return true
        val style = img.attr("style").lowercase()
        return PIXEL_STYLE_W.containsMatchIn(style) && PIXEL_STYLE_H.containsMatchIn(style)
    }

    private fun isHidden(img: Element) = HIDDEN_STYLE.containsMatchIn(img.attr("style").lowercase())

    private fun leadingInt(s: String): Int? {
        val t = s.trim()
        var end = 0
        if (end < t.length && (t[end] == '-' || t[end] == '+')) end++
        val digits = end
        while (end < t.length && t[end].isDigit() && end - digits < 9) end++
        return if (end > digits) t.substring(0, end).toIntOrNull() else null
    }

    private fun attributes(el: Element, state: State) {
        val tag = el.normalName()
        for (attr in el.attributes().asList().map { it.key }) {
            val key = attr.lowercase()
            if (key !in ALLOWED_ATTRS) {
                el.removeAttr(attr)
                continue
            }
            val value = el.attr(attr)
            when (key) {
                "href" -> {
                    val s = squeeze(value)
                    val scheme = schemeOf(s)
                    when {
                        tag != "a" -> el.removeAttr(attr)
                        scheme in setOf("http", "https", "mailto", "tel") -> el.attr(attr, s)
                        scheme == null && s.startsWith("//") -> el.attr(attr, "https:$s")
                        else -> el.removeAttr(attr)
                    }
                }
                "src" -> {
                    // pictures were handled before; other elements have no use for it
                    if (tag != "img") el.removeAttr(attr)
                    else {
                        val s = squeeze(value)
                        val scheme = schemeOf(s)
                        val ok = scheme == "cid" || (scheme == "data" && DATA_IMG.containsMatchIn(s)) || isRemote(s)
                        if (!ok) el.removeAttr(attr)
                    }
                }
                "background" -> {
                    val s = squeeze(value)
                    val scheme = schemeOf(s)
                    when {
                        scheme == "cid" && state.pictures != null -> {
                            val own = state.pictures.own(value.trim(), "", true)
                            if (own != null) el.attr(attr, own) else el.removeAttr(attr)
                        }
                        scheme == "cid" || (scheme == "data" && DATA_IMAGE.containsMatchIn(s)) -> Unit
                        isRemote(s) -> {
                            val allowed = remotePicture(value, state)
                            if (allowed != null) el.attr(attr, state.pictures?.remote(allowed, true) ?: allowed) else el.removeAttr(attr)
                        }
                        else -> el.removeAttr(attr)
                    }
                }
                "style" -> el.attr(attr, css(value, state))
            }
        }
    }

    private fun styleElement(el: Element, state: State) {
        val css = el.data().ifEmpty { el.text() }
        // A decoded escape must not turn into the end of the element.
        val cleaned = lightSchemeOnly(css(css, state)).replace("<", "\\3c ")
        el.empty()
        el.appendChild(org.jsoup.nodes.DataNode(cleaned))
    }

    private fun lightSchemeOnly(css: String): String = css
        .replace(Regex("\\(\\s*prefers-color-scheme\\s*:\\s*dark\\s*\\)", RegexOption.IGNORE_CASE), "(max-width: -1px)")
        .replace(Regex("\\(\\s*prefers-color-scheme\\s*:\\s*light\\s*\\)", RegexOption.IGNORE_CASE), "(min-width: 0px)")

    private fun unescapeCss(css: String): String {
        if (!css.contains('\\')) return css
        return CSS_ESCAPE.replace(css) { m ->
            val hex = m.groups[1]?.value
            if (hex != null) {
                val cp = hex.toInt(16)
                if (cp == 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) "\uFFFD" else String(Character.toChars(cp))
            } else {
                m.groups[2]!!.value
            }
        }
    }

    /** Replaces every address in CSS that would make a request; keeps what loads nothing. */
    private fun css(raw: String, state: State): String {
        var s = unescapeCss(CSS_COMMENT.replace(raw, ""))
        s = CSS_IMPORT.replace(s, "")
        s = BAD_CSS.replace(s, "x(")
        s = IMAGE_SET.replace(s) { m ->
            val hit = IMAGE_SET_FIRST.find(m.value.substringAfter('('))
            val first = hit?.groups?.drop(1)?.firstNotNullOfOrNull { it?.value }
            if (first.isNullOrBlank()) "none" else "url(\"${first.replace("\"", "%22")}\")"
        }
        s = CSS_URL.replace(s) { m ->
            val target = (m.groups[1] ?: m.groups[2] ?: m.groups[3])?.value.orEmpty().trim()
            val squeezed = squeeze(target)
            val scheme = schemeOf(squeezed)
            when {
                squeezed.startsWith("#") -> m.value
                scheme == "cid" && state.pictures != null -> {
                    val own = state.pictures.own(target, "", true)
                    if (own != null) "url(\"${own.replace("\"", "%22")}\")" else "none"
                }
                scheme == "cid" || (scheme == "data" && DATA_IMAGE.containsMatchIn(squeezed)) -> m.value
                isRemote(squeezed) -> {
                    val allowed = remotePicture(target, state)
                    val shown = allowed?.let { state.pictures?.remote(it, true) ?: it }
                    if (shown != null) "url(\"${shown.replace("\"", "%22")}\")" else "none"
                }
                else -> "none"
            }
        }
        return s
    }
}
