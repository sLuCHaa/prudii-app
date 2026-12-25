package com.prudii.mail.rules

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** A mail ready for a narrow page: [html] as sent, [darkHtml] with colours for a dark page. */
data class FittedMail(val html: String, val darkHtml: String) {
    override fun toString(): String = "FittedMail(…(redacted))"
}

/** Prepares a mail that [HtmlSanitizer] has cleaned for a page as narrow as a phone. Adds nothing that loads. */
object MailFit {
    /** Name of the CSS value with the ground of the page; white grounds of a dark mail take it. */
    const val GROUND = MailDark.GROUND

    /** Class of the frame around every outer table: the page may shrink or scroll it without touching the text beside it. */
    const val WIDE = "prudii-wide"

    /** Anything wider than this does not fit on a small phone. */
    private const val NARROW = 320

    /** Words longer than this get places to break: one address in a table would else widen the whole mail. */
    private const val LONG_WORD = 30

    private val WIDTH = Regex("(^|[;{]\\s*)(min-)?width\\s*:\\s*(\\d{1,5})(?:\\.\\d+)?px\\s*(!\\s*important)?", RegexOption.IGNORE_CASE)
    private val FLOATS = Regex("(?:^|;)\\s*float\\s*:\\s*(left|right)", RegexOption.IGNORE_CASE)
    private val HAS_WIDTH = Regex("(?:^|;)\\s*width\\s*:", RegexOption.IGNORE_CASE)
    private val WORD = Regex("\\S{$LONG_WORD,}")

    fun fit(html: String): FittedMail {
        val body = Jsoup.parseBodyFragment(html).also { it.outputSettings().prettyPrint(false) }.body()
        for (el in body.getAllElements()) {
            if (el === body) continue
            when (el.normalName()) {
                "style" -> {
                    val css = fluid(el.data())
                    el.empty()
                    el.appendChild(DataNode(css))
                }
                // The columns share what the table has; their widths are only wishes, but a minimum would keep them apart.
                "td", "th", "col", "colgroup" -> {
                    val style = el.attr("style")
                    if (style.isNotEmpty()) el.attr("style", fluid(style, minimumOnly = true))
                }
                else -> width(el)
            }
        }
        texts(body)
        frames(body)
        val html = body.html()
        MailDark.apply(body)
        return FittedMail(html, body.html())
    }

    private fun width(el: Element) {
        val style = el.attr("style")
        if (style.isNotEmpty()) el.attr("style", fluid(style))
        if (el.normalName() != "table" || HAS_WIDTH.containsMatchIn(style)) return
        val wide = el.attr("width").trim().removeSuffix("px").toIntOrNull() ?: return
        if (wide > NARROW) el.attr("style", "width:100%;max-width:${wide}px;" + el.attr("style"))
    }

    /** Every table that sits in no other table gets a frame, except those that float: they stand beside the text. */
    private fun frames(body: Element) {
        for (table in body.select("table")) {
            if (table.parents().any { it.normalName() == "table" }) continue
            val side = table.attr("align").trim().lowercase()
            if (side == "left" || side == "right" || FLOATS.containsMatchIn(table.attr("style"))) continue
            table.wrap("<div class=\"$WIDE\"></div>")
        }
    }

    /**
     * A fixed width becomes the largest one. Conditions of media queries stand in brackets and stay.
     * With [minimumOnly] only a minimum goes (for the cells of a table, whose widths stay wishes).
     */
    private fun fluid(css: String, minimumOnly: Boolean = false): String = WIDTH.replace(css) { m ->
        val px = m.groupValues[3].toInt()
        val important = if (m.groupValues[4].isEmpty()) "" else " !important"
        when {
            px <= NARROW -> m.value
            m.groupValues[2].isNotEmpty() -> "${m.groupValues[1]}min-width:0$important"
            minimumOnly -> m.value
            else -> "${m.groupValues[1]}width:100%$important;max-width:${px}px$important"
        }
    }

    private fun texts(body: Element) {
        for (el in body.getAllElements()) {
            if (el.normalName() == "style") continue
            for (node in el.textNodes()) {
                val text = node.wholeText
                if (WORD.containsMatchIn(text)) split(node, text)
            }
        }
    }

    private fun split(node: TextNode, text: String) {
        var from = 0
        for (word in WORD.findAll(text)) {
            var last = word.range.first
            for (i in word.range) {
                val cut = i + 1 - last >= LONG_WORD || (i + 1 - last > 3 && text[i] in "/?&=_-.")
                if (!cut || i == word.range.last || text[i].isHighSurrogate()) continue
                node.before(TextNode(text.substring(from, i + 1)))
                node.before(Element("wbr"))
                from = i + 1
                last = from
            }
        }
        node.text(text.substring(from))
    }
}
