package com.prudii.mail.rules

import org.jsoup.Jsoup
import java.net.IDN
import java.net.URLDecoder

enum class LinkWarning { IP_ADDRESS, PUNYCODE, TYPOSQUATTING, EXCESSIVE_SUBDOMAINS, SUSPICIOUS_TLD, URL_SHORTENER, REDIRECT_PARAM, DATA_EXFIL, NOT_ENCRYPTED, OTHER_TEXT }

/** [URL_SHORTENER][LinkWarning.URL_SHORTENER] and [NOT_ENCRYPTED][LinkWarning.NOT_ENCRYPTED] alone do not make a link unsafe. */
data class LinkResult(val host: String, val warnings: List<LinkWarning>) {
    val safe: Boolean get() = warnings.all { it == LinkWarning.URL_SHORTENER || it == LinkWarning.NOT_ENCRYPTED }
    override fun toString() = "LinkResult(redacted)"
}

/** Ports of `src/lib/linkChecker.ts`, `linkMismatch.ts` and `trackingParams.ts`. The TypeScript code is the reference. */
object LinkCheck {
    private val SUSPICIOUS_TLDS = setOf("tk", "ml", "ga", "cf", "gq", "xyz", "top", "buzz", "club", "icu", "click", "link", "surf", "work")
    private val SHORTENERS = setOf("bit.ly", "tinyurl.com", "t.co", "goo.gl", "ow.ly", "is.gd", "buff.ly", "cutt.ly", "short.io", "tiny.cc", "lnkd.in")
    private val BRANDS: List<Pair<String, List<String>>> = listOf(
        "google" to listOf("google.com", "google.co", "googleapis.com", "gstatic.com", "youtube.com"),
        "paypal" to listOf("paypal.com", "paypal.me"),
        "microsoft" to listOf("microsoft.com", "live.com", "outlook.com", "office.com", "office365.com", "microsoftonline.com"),
        "amazon" to listOf("amazon.com", "amazon.co", "amazonaws.com", "amzn.to"),
        "apple" to listOf("apple.com", "icloud.com"),
        "facebook" to listOf("facebook.com", "fb.com", "meta.com"),
        "netflix" to listOf("netflix.com"),
        "bank" to emptyList(),
        "signin" to emptyList(),
        "login" to emptyList(),
    )
    private val REDIRECT_KEYS = setOf("url", "redirect", "next", "goto", "return_to", "target", "dest")
    private val TRACKING_PARAMS = setOf(
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "twclid", "yclid", "igshid", "mc_cid", "mc_eid", "mkt_tok", "_hsenc",
        "_hsmi", "oly_anon_id", "oly_enc_id", "vero_id", "vero_conv", "ck_subscriber_id", "li_fat_id",
    )
    private val PROTECTION_HOSTS = listOf("safelinks.protection.outlook.com", "urldefense.com", "urldefense.proofpoint.com", "mimecast.com", "sophos.com")
    private val FILE_EXTENSIONS = setOf("js", "py", "md", "sh", "ts", "rs", "cc", "rb", "pl", "ps", "cs", "pm", "so", "sc", "vb", "rc", "ml", "hs")
    private val COMMON_TLDS = setOf("com", "net", "org", "info", "biz", "edu", "gov", "app", "dev", "online", "shop", "site", "xyz", "top")

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val IP_TEXT = Regex("^(?:https?://)?(\\d{1,3}(?:\\.\\d{1,3}){3})(?::\\d+)?(?:[/?#]\\S*)?$", RegexOption.IGNORE_CASE)
    private val ADDRESS_TEXT = Regex(
        "^(?:(https?://)|(www\\.))?((?:[a-z0-9\\u00a1-\\uffff](?:[a-z0-9\\u00a1-\\uffff-]*[a-z0-9\\u00a1-\\uffff])?\\.)+([a-z\\u00a1-\\uffff]{2,}))(?::\\d+)?(?:[/?#]\\S*)?$",
        RegexOption.IGNORE_CASE,
    )
    private val URL_PARTS = Regex("^(https?)://([^/?#]*)([^?#]*)(\\?[^#]*)?(#.*)?$", RegexOption.IGNORE_CASE)

    private class Parts(val https: Boolean, val host: String, val path: String, val query: String?, val fragment: String?, val authority: String)

    private fun parse(url: String): Parts? {
        val m = URL_PARTS.matchEntire(url.trim().filter { it != '\t' && it != '\n' && it != '\r' }) ?: return null
        val authority = m.groupValues[2]
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) hostPort.substringBefore(']') + "]" else hostPort.substringBefore(':')
        val ascii = try { IDN.toASCII(host.trim('.'), IDN.ALLOW_UNASSIGNED).lowercase() } catch (_: Exception) { return null }
        if (ascii.isEmpty()) return null
        return Parts(m.groupValues[1].equals("https", true), ascii, m.groupValues[3], m.groups[4]?.value, m.groups[5]?.value, authority)
    }

    private fun isIp(host: String) = IPV4.matches(host) || host.startsWith("[")

    private fun label(host: String) = if (isIp(host)) host else registrableDomain(host)

    fun check(href: String, shownText: String?): LinkResult {
        val url = parse(href) ?: return LinkResult("", emptyList())
        val host = url.host
        val warnings = ArrayList<LinkWarning>()
        if (isIp(host)) warnings += LinkWarning.IP_ADDRESS
        if (host.split('.').any { it.startsWith("xn--") }) warnings += LinkWarning.PUNYCODE
        for ((brand, legit) in BRANDS) {
            if (host.contains(brand)) {
                if (legit.none { host == it || host.endsWith(".$it") }) {
                    warnings += LinkWarning.TYPOSQUATTING
                    break
                }
            }
        }
        if (host.count { it == '.' } > 3) warnings += LinkWarning.EXCESSIVE_SUBDOMAINS
        if (host.substringAfterLast('.') in SUSPICIOUS_TLDS) warnings += LinkWarning.SUSPICIOUS_TLD
        if (!url.https) warnings += LinkWarning.NOT_ENCRYPTED
        if (host in SHORTENERS) return LinkResult(host, warnings + LinkWarning.URL_SHORTENER)
        val query = url.query?.drop(1).orEmpty()
        if (pairs(query).any { (k, v) -> k.lowercase() in REDIRECT_KEYS && (v.startsWith("http://", true) || v.startsWith("https://", true)) }) {
            warnings += LinkWarning.REDIRECT_PARAM
        }
        if (url.query != null && url.query.length > 500) warnings += LinkWarning.DATA_EXFIL
        val shown = shownText?.let { shownHost(normalize(it)) }
        if (shown != null && shown != host && label(shown) != label(host)) warnings += LinkWarning.OTHER_TEXT
        return LinkResult(host, warnings)
    }

    // ---- tracking parameters

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun pairs(query: String): List<Pair<String, String>> = query.split('&').filter { it.isNotEmpty() }.map {
        val eq = it.indexOf('=')
        if (eq < 0) decode(it) to "" else decode(it.substring(0, eq)) to decode(it.substring(eq + 1))
    }

    private fun encode(s: String): String {
        val out = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            when {
                c == ' '.code -> out.append('+')
                c in '0'.code..'9'.code || c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c == '*'.code || c == '-'.code || c == '.'.code || c == '_'.code ->
                    out.append(c.toChar())
                else -> out.append('%').append("%02X".format(c))
            }
        }
        return out.toString()
    }

    /** Removes `utm_*` and known click identifiers; an URL without any is returned as it came. */
    fun stripTracking(url: String): String {
        val parts = parse(url) ?: return url
        val query = parts.query?.drop(1) ?: return url
        val all = pairs(query)
        val kept = all.filter { (k, _) -> val low = k.lowercase(); !(low.startsWith("utm_") || low in TRACKING_PARAMS) }
        if (kept.size == all.size) return url
        val hostPort = parts.authority.substringAfterLast('@')
        val userInfo = if ('@' in parts.authority) parts.authority.substringBeforeLast('@') + "@" else ""
        val lowered = if (hostPort.startsWith("[")) hostPort.lowercase() else hostPort.substringBefore(':').lowercase() + hostPort.substring(hostPort.substringBefore(':').length)
        val scheme = if (parts.https) "https" else "http"
        val path = parts.path.ifEmpty { "/" }
        val newQuery = if (kept.isEmpty()) "" else "?" + kept.joinToString("&") { (k, v) -> encode(k) + "=" + encode(v) }
        return "$scheme://$userInfo$lowered$path$newQuery${parts.fragment.orEmpty()}"
    }

    // ---- shown text against target

    private fun normalize(text: String) = text.replace(Regex("\\s+"), " ").trim()

    /** The host the text claims to be, or null if it is no address. IPs are returned as written. */
    private fun shownHost(text: String): String? {
        if (text.isEmpty() || text.length > 300) return null
        IP_TEXT.matchEntire(text)?.let { return it.groupValues[1] }
        val m = ADDRESS_TEXT.matchEntire(text) ?: return null
        val bare = m.groups[1] == null && m.groups[2] == null
        val tld = m.groupValues[4].lowercase()
        if (bare) {
            if (tld in FILE_EXTENSIONS) return null
            if (tld.length > 2 && tld !in COMMON_TLDS) return null
        }
        return try { IDN.toASCII(m.groupValues[3].lowercase(), IDN.ALLOW_UNASSIGNED).lowercase() } catch (_: Exception) { null }
    }

    private fun protectedHost(host: String) = PROTECTION_HOSTS.any { host == it || host.endsWith(".$it") }

    /** The text of each link by its address (the first one if an address occurs twice); at most 500 links. */
    fun texts(html: String): Map<String, String> {
        if (html.isBlank()) return emptyMap()
        val found = LinkedHashMap<String, String>()
        try {
            for (a in Jsoup.parse(html).getElementsByTag("a").take(500)) {
                val href = a.attr("href")
                if (href.isNotBlank()) found.putIfAbsent(href, normalize(a.text()))
            }
        } catch (_: Exception) {
            // Broken markup: what was found so far stands.
        }
        return found
    }

    /** Links whose text names another site than the target. At most three, none for bulk mail. */
    fun mismatches(html: String, bulk: Boolean): List<ScamReason> {
        if (bulk || html.isBlank()) return emptyList()
        val found = LinkedHashMap<String, ScamReason>()
        try {
            var seen = 0
            for (a in Jsoup.parse(html).getElementsByTag("a")) {
                if (!a.hasAttr("href")) continue
                if (++seen > 500) break
                val url = parse(a.attr("href")) ?: continue
                val host = url.host
                if (TrackerFilter.isListedHost(host) || protectedHost(host)) continue
                val shown = shownHost(normalize(a.text()))
                val realIsIp = isIp(host)
                if (shown == null && !realIsIp) continue
                if (shown == host) continue
                val real = if (realIsIp) host else registrableDomain(host)
                val shownLabel = if (shown == null) "" else if (isIp(shown)) shown else registrableDomain(shown)
                if (shownLabel == real) continue
                found.putIfAbsent("$shownLabel|$real", ScamReason("link_mismatch", mapOf("shown" to shownLabel, "real" to real)))
                if (found.size >= 3) break
            }
        } catch (_: Exception) {
            // Broken markup: what was found so far stands.
        }
        return found.values.toList()
    }
}
