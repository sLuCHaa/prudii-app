package com.prudii.mail.rules

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

data class SignatureImport(val html: String, val text: String, val missingImages: Int) {
    override fun toString(): String = "SignatureImport(…(redacted), missingImages=$missingImages)"
}

sealed interface SignatureResult {
    data class Ok(val import: SignatureImport) : SignatureResult
    data object Empty : SignatureResult
    data object TooLarge : SignatureResult
}

private const val MAX_INPUT_BYTES = 1024 * 1024
private const val MAX_RESULT_CHARS = 500 * 1024

private val META_CHARSET = Regex("charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9_.:-]+)", RegexOption.IGNORE_CASE)
private val HTML_HINT = Regex("<\\s*(html|body|div|p|span|table|br|img|a|b|i|font|style|h[1-6])\\b", RegexOption.IGNORE_CASE)
private val CSS_RULE = Regex("([^{}]+)\\{([^{}]*)\\}")
private val CSS_COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)

/**
 * Turns the bytes of a signature file (HTML or plain text) into cleaned HTML plus a text version.
 * Reads at most 1 MB; the result is at most 500 KB. Content is never logged.
 */
fun importSignature(bytes: ByteArray): SignatureResult {
    if (bytes.size > MAX_INPUT_BYTES) return SignatureResult.TooLarge
    if (bytes.isEmpty()) return SignatureResult.Empty
    val raw = decodeSignature(bytes)
    if (raw.isBlank()) return SignatureResult.Empty

    val source = if (HTML_HINT.containsMatchIn(raw)) raw else plainToHtml(raw)
    val doc = Jsoup.parse(source)
    doc.outputSettings().prettyPrint(false)
    inlineStyles(doc)
    val missing = removeLocalImages(doc)
    val cleaned = HtmlSanitizer.clean(doc.body().html(), allowRemoteImages = true).trim()

    val body = Jsoup.parseBodyFragment(cleaned)
    body.outputSettings().prettyPrint(false)
    val hasImage = body.body().select("img").isNotEmpty()
    val text = textOf(body.body())
    if (text.isBlank() && !hasImage) return SignatureResult.Empty
    if (cleaned.length > MAX_RESULT_CHARS) return SignatureResult.TooLarge
    return SignatureResult.Ok(SignatureImport(cleaned, text, missing))
}

/** The text version of a (cleaned) HTML signature, as it goes into the text part of a mail. */
fun signatureText(html: String): String {
    val body = Jsoup.parseBodyFragment(html)
    body.outputSettings().prettyPrint(false)
    return textOf(body.body())
}

/** A plain-text signature as HTML: the text is escaped and every line break becomes `<br>`. Nothing of it is cleaned or cut. */
fun plainSignatureHtml(text: String): String =
    escape(text.replace("\r\n", "\n").replace('\r', '\n').trim()).replace("\n", "<br>")

/** Marks the divider that the desktop app (and this one) puts in front of a signature; a signature that has it gets no second one. */
const val SIGNATURE_DIVIDER_MARK = "data-prudii-divider"

/** The light accent of the divider in a sent mail, whatever the design of the phone. */
const val SIGNATURE_DIVIDER_COLOR = "#B4522E"

fun hasSignatureDivider(html: String): Boolean = html.contains(SIGNATURE_DIVIDER_MARK)

/**
 * The signature with a short line in front, as a table (Outlook on Windows ignores the width of a div): 20 px above, 48 x 2 px
 * in [color], 14 px below. The same as `addSignatureDivider` on the desktop. A signature that has one, or shows nothing, stays as it is.
 */
fun addSignatureDivider(html: String, color: String = SIGNATURE_DIVIDER_COLOR): String {
    if (hasSignatureDivider(html)) return html
    val shows = html.contains(Regex("<img\\b", RegexOption.IGNORE_CASE)) || html.replace(Regex("<[^>]*>"), "").replace("&nbsp;", "").isNotBlank()
    if (!shows) return html
    fun spacer(px: Int) =
        "<tr><td height=\"$px\" style=\"height:${px}px;font-size:${px}px;line-height:${px}px;mso-line-height-rule:exactly\">&nbsp;</td></tr>"
    val line = "<tr><td width=\"48\" height=\"2\" bgcolor=\"$color\" style=\"width:48px;height:2px;background-color:$color;" +
        "font-size:2px;line-height:2px;mso-line-height-rule:exactly\">&nbsp;</td></tr>"
    return "<table $SIGNATURE_DIVIDER_MARK role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" " +
        "style=\"border-collapse:collapse\">${spacer(20)}$line${spacer(14)}</table>" + html
}

private fun decodeSignature(bytes: ByteArray): String {
    fun bom(n: Int) = bytes.size >= n
    if (bom(3) && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bom(2) && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    if (bom(2) && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
    val declared = META_CHARSET.find(head)?.groupValues?.get(1)
    if (declared != null) {
        val cs = runCatching { Charset.forName(declared) }.getOrNull()
        if (cs != null) {
            // A page that says ISO-8859-1 is read as windows-1252, like browsers do.
            val effective = if (cs.name().equals("ISO-8859-1", true)) Charset.forName("windows-1252") else cs
            return String(bytes, effective)
        }
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        String(bytes, Charset.forName("windows-1252"))
    }
}

private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun plainToHtml(text: String): String =
    text.replace("\r\n", "\n").replace('\r', '\n').trim()
        .split(Regex("\n\\s*\n"))
        .filter { it.isNotBlank() }
        .joinToString("") { "<p>" + escape(it.trim()).replace("\n", "<br>") + "</p>" }

/** Writes the rules of every <style> block into the style attributes of the matching elements. Existing attributes win. */
private fun inlineStyles(doc: Document) {
    val rules = ArrayList<Pair<String, String>>()
    for (style in doc.select("style")) {
        val css = CSS_COMMENT.replace(style.data(), "")
        for (m in CSS_RULE.findAll(css)) {
            val selector = m.groupValues[1].trim()
            if (selector.startsWith("@") || selector.isEmpty()) continue
            val decls = m.groupValues[2].trim().trimEnd(';')
            if (decls.isNotEmpty()) rules.add(selector to decls)
        }
    }
    for ((selector, decls) in rules) {
        for (part in selector.split(',')) {
            val sel = part.trim()
            if (sel.isEmpty()) continue
            val found = try { doc.select(sel) } catch (e: Exception) { continue }
            for (el in found) {
                val existing = el.attr("style").trim().trimEnd(';')
                el.attr("style", if (existing.isEmpty()) decls else "$decls;$existing")
            }
        }
    }
    doc.select("style").remove()
}

/** Removes pictures that only exist on the sender's disk (relative path, file:, cid:). Returns how many. */
private fun removeLocalImages(doc: Document): Int {
    var n = 0
    val gone = ArrayList<Element>()
    for (img in doc.select("img")) {
        val src = img.attr("src").trim()
        val lower = src.lowercase()
        val ok = lower.startsWith("https:") || lower.startsWith("data:image")
        if (!ok) {
            gone.add(img)
            n++
        }
    }
    gone.forEach { it.remove() }
    return n
}

private fun textOf(body: Element): String {
    val copy = body.clone()
    copy.select("br").append("\\n")
    copy.select("p, div, tr, li, h1, h2, h3, h4, h5, h6, blockquote").prepend("\\n").append("\\n")
    return copy.text().replace("\\n", "\n")
        .lines().joinToString("\n") { it.trim() }
        .replace(Regex("\n{3,}"), "\n\n").trim()
}
