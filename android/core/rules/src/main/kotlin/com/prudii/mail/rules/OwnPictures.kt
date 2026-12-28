package com.prudii.mail.rules

import java.text.Normalizer
import org.jsoup.parser.Parser

/** A part of the mail that could be a picture shown in the text. */
data class OwnPart(val name: String?, val mime: String?, val contentId: String?, val location: String?)

/** Finds the part a picture of the mail text points to. Answers null when it is not sure: a placeholder is better than a wrong picture. */
class OwnPictures(private val parts: List<OwnPart>) {

    fun find(ref: String, alt: String?): Int? {
        val r = ref.filter { it.code > 0x20 && it.code != 0x7f }
        val scheme = schemeOf(r)
        val own = hullCid(r)
        return when {
            scheme == "cid" || own != null -> {
                val id = norm((own ?: r).substring(4))
                byContentId(id) ?: byName(id.substringBefore('@')) ?: byName(alt)
            }
            scheme == "http" || scheme == "https" || r.startsWith("//") -> byLocation(norm(r))
            scheme == null || scheme == "blob" || scheme == "file" -> {
                byLocation(norm(r)) ?: byName(alt) ?: byName(lastSegment(r))
            }
            else -> null
        }
    }

    private fun byContentId(id: String): Int? {
        if (id.isEmpty()) return null
        return parts.indexOfFirst { it.contentId != null && norm(it.contentId) == id }.takeIf { it >= 0 }
    }

    private fun byLocation(loc: String): Int? {
        if (loc.isEmpty()) return null
        return parts.indexOfFirst { it.location != null && norm(it.location) == loc }.takeIf { it >= 0 }
    }

    private fun byName(name: String?): Int? {
        val n = norm(name.orEmpty())
        if (n.isEmpty()) return null
        val hits = parts.indices.filter { i ->
            val p = parts[i]
            p.name != null && norm(p.name) == n && isImage(p)
        }
        return hits.singleOrNull()
    }

    private fun isImage(p: OwnPart): Boolean {
        if (p.mime?.startsWith("image/", ignoreCase = true) == true) return true
        val ext = p.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in IMAGE_EXT
    }

    companion object {
        private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "avif", "heic", "heif", "tif", "tiff", "svg")
        private val CID_REF = Regex("cid:([^\"'\\s)>]+)", RegexOption.IGNORE_CASE)
        private val HULL = Regex("(?:^|/)Attachment/([A-Za-z0-9+/_=-]+)$")

        /** Entities, percent codes, angle brackets, case and Unicode form (names from a Mac) made equal. */
        fun norm(raw: String): String {
            val unescaped = Parser.unescapeEntities(raw, false)
            val s = Normalizer.normalize(percentDecode(unescaped), Normalizer.Form.NFC)
            return s.trim().trim('<', '>').trim().lowercase()
        }

        private fun percentDecode(s: String): String {
            if (!s.contains('%')) return s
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
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        private fun schemeOf(s: String): String? {
            val colon = s.indexOf(':')
            if (colon <= 0) return null
            val head = s.substring(0, colon)
            if (head.any { !(it.isLetterOrDigit() || it == '+' || it == '-' || it == '.') }) return null
            return head.lowercase()
        }

        /** GMX and WEB.DE write `Attachment/<base64 of cid:…>`. */
        private fun hullCid(r: String): String? {
            val m = HULL.find(r) ?: return null
            val decoded = try {
                String(java.util.Base64.getUrlDecoder().decode(m.groupValues[1].replace('+', '-').replace('/', '_').trimEnd('=')), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return decoded.takeIf { it.startsWith("cid:", ignoreCase = true) }
        }

        private fun lastSegment(r: String): String = r.substringBefore('#').substringBefore('?').substringAfterLast('/')

        /** Whether the text of the mail points to the part with this Content-ID or Content-Location. */
        fun refersTo(html: String, contentId: String?, location: String?): Boolean {
            if (contentId != null) {
                val id = norm(contentId)
                if (id.isNotEmpty() && CID_REF.findAll(html).any { norm(it.groupValues[1]) == id }) return true
            }
            if (location != null) {
                val loc = norm(location)
                if (loc.isNotEmpty() && norm(html).contains(loc)) return true
            }
            return false
        }
    }
}
