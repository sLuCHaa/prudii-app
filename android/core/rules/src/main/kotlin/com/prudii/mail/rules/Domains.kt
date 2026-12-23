package com.prudii.mail.rules

/** Port of `src-tauri/src/scam/domain.rs`. The Rust code is the reference. */

private val SECOND_LEVEL = setOf(
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp", "com.br", "net.br",
    "co.nz", "co.za", "com.mx", "com.tr", "com.cn", "co.in", "co.kr",
)

private val LEGIT_NEIGHBOURS = setOf("mail.com", "email.com", "cloud.com", "alster.de", "offices.com")

fun domainOf(address: String): String? {
    val trimmed = address.trim()
    val at = trimmed.lastIndexOf('@')
    if (at < 0) return null
    val domain = trimmed.substring(at + 1).trim().trim { it == '>' || it == '.' }.lowercase()
    return domain.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) }
}

fun registrableDomain(host: String): String {
    val clean = host.trim().trim('.').lowercase()
    val labels = clean.split('.')
    if (labels.size <= 2) return clean
    val lastTwo = labels.takeLast(2).joinToString(".")
    val keep = if (lastTwo in SECOND_LEVEL) 3 else 2
    return labels.takeLast(keep).joinToString(".")
}

private fun confusableFold(name: String): String =
    name.replace("rn", "m").replace("vv", "w").map {
        when (it) {
            '1', 'i' -> 'l'
            '0' -> 'o'
            else -> it
        }
    }.joinToString("")

private fun distance(a: String, b: String): Int {
    val x = a.codePoints().toArray()
    val y = b.codePoints().toArray()
    var prev = IntArray(y.size + 1) { it }
    for (i in x.indices) {
        val cur = IntArray(y.size + 1)
        cur[0] = i + 1
        for (j in y.indices) {
            val cost = if (x[i] != y[j]) 1 else 0
            cur[j + 1] = minOf(prev[j] + cost, prev[j + 1] + 1, cur[j] + 1)
        }
        prev = cur
    }
    return prev[y.size]
}

private fun count(s: String): Int = s.codePointCount(0, s.length)

private fun splitName(domain: String): Pair<String, String>? {
    val reg = registrableDomain(domain)
    val dot = reg.indexOf('.')
    if (dot < 0) return null
    return reg.substring(0, dot) to reg.substring(dot + 1)
}

internal fun isConfusable(candidate: String, known: String): Boolean {
    val (cn, ct) = splitName(candidate) ?: return false
    val (kn, kt) = splitName(known) ?: return false
    return ct == kt && cn != kn && confusableFold(cn) == confusableFold(kn)
}

internal fun isLookalike(candidate: String, known: String): Boolean {
    if (registrableDomain(candidate) in LEGIT_NEIGHBOURS) return false
    val (cn, ct) = splitName(candidate) ?: return false
    val (kn, kt) = splitName(known) ?: return false
    if (ct != kt || cn == kn || Math.abs(count(cn) - count(kn)) > 2) return false
    val cf = confusableFold(cn)
    val kf = confusableFold(kn)
    if (cf == kf) return true
    val max = if (count(kn) >= 10) 2 else 1
    val sameLength = count(cf) == count(kf)
    return count(kn) >= 5 && (sameLength || count(kn) >= 7) && distance(cf, kf) <= max
}

private fun isAlnum(cp: Int) = Character.isLetterOrDigit(cp)

internal fun addressInText(text: String): String? {
    val cps = text.codePoints().toArray()
    fun localOk(c: Int) = isAlnum(c) || (c < 128 && c.toChar() in ".%+-_")
    fun domainOk(c: Int) = isAlnum(c) || (c < 128 && c.toChar() in ".-")
    for (at in cps.indices) {
        if (cps[at] != '@'.code) continue
        var start = at
        while (start > 0 && localOk(cps[start - 1])) start--
        var end = at + 1
        while (end < cps.size && domainOk(cps[end])) end++
        val domain = String(cps, at + 1, end - at - 1).trimEnd('.')
        if (start < at && domain.contains('.') && !domain.startsWith('.')) {
            val local = String(cps, start, at - start)
            return "$local@$domain".lowercase()
        }
    }
    return null
}
