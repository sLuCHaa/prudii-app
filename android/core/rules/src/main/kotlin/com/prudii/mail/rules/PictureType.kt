package com.prudii.mail.rules

/** Tells what a picture really is from its first bytes, whatever the mail claims. */
object PictureType {
    fun sniff(bytes: ByteArray): String? {
        val n = bytes.size
        fun at(i: Int) = if (i < n) bytes[i].toInt() and 0xff else -1
        fun ascii(from: Int, text: String) = text.indices.all { at(from + it) == text[it].code }
        if (n >= 4 && at(0) == 0x89 && ascii(1, "PNG")) return "png"
        if (n >= 3 && at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff) return "jpeg"
        if (n >= 4 && ascii(0, "GIF8")) return "gif"
        if (n >= 12 && ascii(0, "RIFF") && ascii(8, "WEBP")) return "webp"
        if (n >= 12 && ascii(4, "ftyp")) {
            val brand = String(bytes, 8, 4, Charsets.ISO_8859_1)
            if (brand == "avif" || brand == "avis") return "avif"
            if (brand in HEIC_BRANDS) return "heic"
        }
        if (n >= 4 && ((ascii(0, "II") && at(2) == 0x2a && at(3) == 0) || (ascii(0, "MM") && at(2) == 0 && at(3) == 0x2a))) return "tiff"
        if (n >= 6 && at(0) == 0 && at(1) == 0 && at(2) == 1 && at(3) == 0 && at(4) > 0) return "ico"
        if (n >= 14 && ascii(0, "BM") && at(6) == 0 && at(7) == 0 && at(8) == 0 && at(9) == 0) return "bmp"
        if (looksLikeSvg(bytes)) return "svg"
        return null
    }

    private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")

    private fun looksLikeSvg(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!head.startsWith("<")) return false
        val low = head.lowercase()
        return low.contains("<svg") && !low.contains("<html")
    }

    /** The type the WebView needs; null for pictures it cannot show (heic, tiff). */
    fun mimeOf(type: String): String? = when (type) {
        "png" -> "image/png"
        "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "avif" -> "image/avif"
        "svg" -> "image/svg+xml"
        else -> null
    }
}
