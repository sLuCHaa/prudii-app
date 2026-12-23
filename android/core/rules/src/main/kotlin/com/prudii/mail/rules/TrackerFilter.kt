package com.prudii.mail.rules

/**
 * Known tracking domains. The list is the desktop file `src/lib/trackerDomains.json`,
 * copied into the resources when building (no second list in the repo).
 */
object TrackerFilter {
    private val PREFIXES = listOf("pixel.", "track.", "open.", "trk.", "click.", "beacon.", "img.", "t.", "e.", "o.")

    private val domains: Map<String, String> by lazy {
        val text = TrackerFilter::class.java.getResourceAsStream("/trackerDomains.json")?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        Regex("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"").findAll(text).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
    }

    val size: Int get() = domains.size

    /** Host of an address like `https://user@Host:443/x`, `//host/x` or `host/x`, lower case; empty if none. */
    fun hostOf(url: String): String {
        var s = url.trim()
        val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:").find(s)
        if (scheme != null) s = s.substring(scheme.value.length)
        if (!s.startsWith("//")) {
            if (scheme != null) return ""
        } else {
            s = s.substring(2)
        }
        val end = s.indexOfAny(charArrayOf('/', '?', '#', '\\'))
        var authority = if (end >= 0) s.substring(0, end) else s
        authority = authority.substringAfterLast('@')
        if (authority.startsWith("[")) return ""
        val host = authority.substringBefore(':').trim('.').lowercase()
        return if (host.isNotEmpty() && host.none { it.isWhitespace() }) host else ""
    }

    private fun knownDomain(host: String): String? {
        if (host in domains) return host
        val parts = host.split('.')
        for (i in 1 until parts.size - 1) {
            val parent = parts.drop(i).joinToString(".")
            if (parent in domains) return parent
        }
        return null
    }

    fun companyOf(host: String): String? = knownDomain(host.lowercase())?.let { domains[it] }

    internal fun isTrackerHost(host: String): Boolean =
        host.isNotEmpty() && (knownDomain(host) != null || PREFIXES.any { host.startsWith(it) })

    /** Only the list of tracking companies: a link to a host with a prefix like `click.` is not thereby a tracker link. */
    internal fun isListedHost(host: String): Boolean = host.isNotEmpty() && knownDomain(host) != null

    fun isTracker(url: String): Boolean = isTrackerHost(hostOf(url))
}
