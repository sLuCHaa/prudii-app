package com.prudii.mail.rules

import java.util.IdentityHashMap
import kotlin.math.abs
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element

/**
 * Gives a clean mail colours for a dark page. Pale grounds turn dark and keep their hue; dark ones and those in a strong
 * colour (a button, a brand) stay as the sender made them, so a mail that is dark by itself stays the same. Text only
 * changes where it could not be read on its new ground. Pictures are never touched.
 */
internal object MailDark {
    /** The page's own ground, which white turns into. The page may set another one with this name. */
    const val GROUND = "--prudii-ground"
    private const val PAGE = 0x1D1D20
    private const val TEXT = 0x1A1A1A
    private const val WHITE = 0xFFFFFF
    private const val LINK = 0x2563EB
    private const val QUOTE = 0x6B7280
    private const val READABLE = 4.5
    private const val MAX_RULES = 400

    private val DECLARATION = Regex("(?:^|[;{])\\s*(background(?:-color|-image)?|color)\\s*:\\s*([^;}]+)", RegexOption.IGNORE_CASE)
    private val BORDER = Regex("((?:^|[;{])\\s*border(?:-[a-z]+)*\\s*:)([^;}]+)", RegexOption.IGNORE_CASE)
    private val COLOUR = Regex("#([0-9a-f]{8}|[0-9a-f]{6}|[0-9a-f]{3,4})\\b|rgba?\\(([^)]*)\\)|(?<![-\\w.#])([a-z]+)(?![-\\w(])", RegexOption.IGNORE_CASE)
    private val URL = Regex("url\\([^)]*\\)", RegexOption.IGNORE_CASE)
    private val NAMES = mapOf(
        "black" to 0x000000, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "blue" to 0x0000FF, "navy" to 0x000080,
        "yellow" to 0xFFFF00, "orange" to 0xFFA500, "purple" to 0x800080, "maroon" to 0x800000, "teal" to 0x008080, "olive" to 0x808000,
        "gray" to 0x808080, "grey" to 0x808080, "silver" to 0xC0C0C0, "dimgray" to 0x696969, "dimgrey" to 0x696969,
        "darkgray" to 0xA9A9A9, "darkgrey" to 0xA9A9A9, "lightgray" to 0xD3D3D3, "lightgrey" to 0xD3D3D3, "gainsboro" to 0xDCDCDC,
        "whitesmoke" to 0xF5F5F5, "snow" to 0xFFFAFA, "ivory" to 0xFFFFF0, "beige" to 0xF5F5DC, "aliceblue" to 0xF0F8FF,
        "darkblue" to 0x00008B, "midnightblue" to 0x191970, "darkgreen" to 0x006400, "darkred" to 0x8B0000, "crimson" to 0xDC143C,
        "darkslategray" to 0x2F4F4F, "darkslategrey" to 0x2F4F4F, "windowtext" to 0x000000, "window" to 0xFFFFFF,
    )

    /** What the mail says about one element. */
    private class Look {
        var ground: Int? = null
        var text: Int? = null
        var inherits = false
        var picture = false
        var gradient = false
        var fixedGround = false
        var fixedText = false
    }

    /** What an element hands on: its ground and text as sent, and as shown now. */
    private class State(val oldGround: Int, val newGround: Int, val oldText: Int, val newText: Int)

    fun apply(body: Element) {
        val looks = IdentityHashMap<Element, Look>()
        fun look(el: Element) = looks.getOrPut(el) { Look() }
        val rules = body.select("style").flatMap { rules(it.data()) }.take(MAX_RULES).sortedBy { weight(it.first) }
        for ((selector, declarations) in rules) {
            if (!DECLARATION.containsMatchIn(declarations)) continue
            val hits = try { body.select(selector) } catch (_: Exception) { continue }
            for (el in hits) read(declarations, look(el))
        }
        val states = IdentityHashMap<Element, State>()
        val start = State(WHITE, PAGE, TEXT, readable(TEXT, PAGE))
        for (el in body.getAllElements()) {
            val name = el.normalName()
            if (name == "style") continue
            if (el.hasAttr("bgcolor")) colour(el.attr("bgcolor"))?.let { v -> look(el).let { if (it.ground == null) it.ground = v } }
            if (el.hasAttr("background")) look(el).picture = true
            if (name == "font" && el.hasAttr("color")) colour(el.attr("color"))?.let { v -> look(el).let { if (it.text == null) it.text = v } }
            val style = el.attr("style")
            if (style.isNotEmpty()) read(style, look(el))
            val above = el.parent()?.let { states[it] } ?: start
            val own = looks[el]
            states[el] = if (el === body) state(null, start, own, name, false) else state(el, above, own, name, el.hasAttr("href"))
            if (BORDER.containsMatchIn(el.attr("style"))) el.attr("style", borders(el.attr("style")))
        }
        for (style in body.select("style")) {
            val css = borders(style.data())
            style.empty()
            style.appendChild(DataNode(css))
        }
    }

    private fun state(el: Element?, above: State, own: Look?, name: String, link: Boolean): State {
        val add = StringBuilder()
        var oldGround = above.oldGround
        var newGround = above.newGround
        if (own?.picture == true) {
            // Light text belongs on a dark picture and the other way round: the part stays as it was sent.
            oldGround = own.ground ?: oldGround
            newGround = oldGround
        } else {
            val ground = own?.ground ?: if (name == "mark") 0xFFFF00 else null
            if (ground != null) {
                oldGround = ground
                newGround = dark(ground)
                if (newGround != ground) {
                    add.append("background-color:").append(if (ground == WHITE) "var($GROUND,${hex(PAGE)})" else hex(newGround)).append("!important;")
                    if (own?.gradient == true) add.append("background-image:none!important;")
                }
            }
        }
        val said = own?.text ?: when {
            own?.inherits == true -> null
            link -> LINK
            name == "blockquote" -> QUOTE
            else -> null
        }
        val oldText = said ?: above.oldText
        val newText = if (newGround == oldGround) oldText else readable(oldText, newGround)
        // The element would show this colour anyway: from above, or from the mail's own rule.
        val shown = if (own?.text != null) oldText else if (link || name == "blockquote") -1 else above.newText
        if (newText != shown) add.append("color:").append(hex(newText)).append("!important;")
        if (el != null && add.isNotEmpty()) {
            val style = el.attr("style").trim().trimEnd(';')
            el.attr("style", if (style.isEmpty()) add.toString() else "$style;$add")
        }
        return State(oldGround, newGround, oldText, newText)
    }

    private fun read(declarations: String, look: Look) {
        for (m in DECLARATION.findAll(declarations)) {
            val value = m.groupValues[2]
            val important = value.contains("!important", ignoreCase = true) || value.contains("! important", ignoreCase = true)
            if (m.groupValues[1].equals("color", ignoreCase = true)) {
                if (look.fixedText && !important) continue
                look.fixedText = important
                look.inherits = value.trim().startsWith("inherit", ignoreCase = true)
                look.text = if (look.inherits) null else colour(value) ?: look.text
            } else {
                if (look.fixedGround && !important) continue
                look.fixedGround = important
                if (URL.containsMatchIn(value)) look.picture = true
                if (value.contains("gradient(", ignoreCase = true)) look.gradient = true
                colour(value)?.let { look.ground = it }
            }
        }
    }

    /** A pale ground turned dark; others stay. */
    internal fun dark(rgb: Int): Int {
        val (h, s, l) = hsl(rgb)
        val chroma = (max(rgb) - min(rgb)) / 255f
        if (l < 0.5f || chroma >= 0.45f) return rgb
        return rgb(h, s.coerceAtMost(0.35f), 0.12f + (1 - l) * 0.6f)
    }

    /** [text] if it can be read on [ground], else the same hue as light or dark as needed. */
    internal fun readable(text: Int, ground: Int): Int {
        if (contrast(text, ground) >= READABLE) return text
        val (h, s, l) = hsl(text)
        val up = luminance(ground) < 0.18
        var light = if (up) maxOf(l, 1 - l).coerceAtMost(0.92f) else minOf(l, 1 - l)
        while (true) {
            val c = rgb(h, s, light)
            if (contrast(c, ground) >= READABLE || light <= 0f || light >= 1f) return c
            light = (light + if (up) 0.04f else -0.04f).coerceIn(0f, 1f)
        }
    }

    private fun borders(css: String): String = BORDER.replace(css) { m ->
        m.groupValues[1] + COLOUR.replace(m.groupValues[2]) { c ->
            val old = colour(c.value)
            if (old == null) c.value else dark(old).let { if (it == old) c.value else hex(lighter(it)) }
        }
    }

    /** A line has to stand out a little from the ground around it. */
    private fun lighter(rgb: Int): Int = hsl(rgb).let { (h, s, l) -> rgb(h, s, l + 0.08f) }

    /** Selector and declarations of the plain rules; what stands in an `@` block does not count. */
    private fun rules(css: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var at = 0
        while (true) {
            val open = css.indexOf('{', at)
            if (open < 0) return out
            val head = css.substring(at, open).substringAfterLast(';').trim()
            var depth = 1
            var end = open + 1
            while (end < css.length && depth > 0) {
                if (css[end] == '{') depth++ else if (css[end] == '}') depth--
                end++
            }
            if (!head.startsWith("@")) {
                val inside = css.substring(open + 1, (end - 1).coerceAtLeast(open + 1))
                head.split(',').map { it.trim() }.filter { it.isNotEmpty() && ':' !in it }.forEach { out += it to inside }
            }
            at = end
        }
    }

    private fun weight(selector: String) =
        selector.count { it == '#' } * 100 + selector.count { it == '.' || it == '[' } * 10 + selector.split(' ', '>').count { it.firstOrNull()?.isLetter() == true }

    /** The first colour in [value]; null if there is none or it lets the ground shine through. */
    internal fun colour(value: String): Int? {
        for (m in COLOUR.findAll(URL.replace(value, " "))) {
            val hex = m.groupValues[1]
            if (hex.isNotEmpty()) {
                val full = if (hex.length <= 4) hex.map { "$it$it" }.joinToString("") else hex
                if (full.length == 8 && full.substring(6).toInt(16) < 128) return null
                return full.substring(0, 6).toInt(16)
            }
            if (m.groupValues[2].isNotEmpty()) {
                val n = m.groupValues[2].split(',', ' ', '/').filter { it.isNotBlank() }.map { it.trim().toDoubleOrNull() ?: return null }
                if (n.size < 3 || (n.size > 3 && n[3] < 0.5)) return null
                return n.take(3).fold(0) { sum, c -> sum * 256 + c.toInt().coerceIn(0, 255) }
            }
            NAMES[m.groupValues[3].lowercase()]?.let { return it }
        }
        return null
    }

    private fun hex(rgb: Int) = "#" + rgb.toString(16).padStart(6, '0')
    private fun red(c: Int) = c shr 16 and 0xFF
    private fun green(c: Int) = c shr 8 and 0xFF
    private fun blue(c: Int) = c and 0xFF
    private fun max(c: Int) = maxOf(red(c), green(c), blue(c))
    private fun min(c: Int) = minOf(red(c), green(c), blue(c))

    private fun hsl(c: Int): Triple<Float, Float, Float> {
        val r = red(c) / 255f
        val g = green(c) / 255f
        val b = blue(c) / 255f
        val high = maxOf(r, g, b)
        val low = minOf(r, g, b)
        val l = (high + low) / 2
        val d = high - low
        if (d == 0f) return Triple(0f, 0f, l)
        val h = when (high) {
            r -> ((g - b) / d + 6) % 6
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return Triple(h * 60, d / (1 - abs(2 * l - 1)), l)
    }

    private fun rgb(h: Float, s: Float, l: Float): Int {
        fun part(n: Int): Int {
            val k = (n + h / 30) % 12
            val v = l - s * minOf(l, 1 - l) * maxOf(-1f, minOf(k - 3, 9 - k, 1f))
            return Math.round(v.coerceIn(0f, 1f) * 255)
        }
        return part(0) shl 16 or (part(8) shl 8) or part(4)
    }

    internal fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    private fun luminance(rgb: Int): Double {
        fun part(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * part(red(rgb)) + 0.7152 * part(green(rgb)) + 0.0722 * part(blue(rgb))
    }
}
