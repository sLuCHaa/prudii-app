package com.prudii.mail.rules

enum class ScamLevel { NONE, CAUTION, WARNING }

data class ScamReason(val code: String, val params: Map<String, String>) {
    override fun toString(): String = "ScamReason($code, …(redacted))"
}

data class ScamResult(val level: ScamLevel, val reasons: List<ScamReason>)

class ScamMail(val fromName: String, val fromAddress: String, val replyTo: List<String>, val headers: Map<String, String>) {
    override fun toString(): String = "ScamMail(redacted)"
}

class ScamContext(
    val ownDomains: Set<String>,
    val knownDomains: Set<String>,
    val knownAddresses: Set<String>,
    val allowed: Set<String>,
) {
    override fun toString(): String = "ScamContext(redacted)"
}

/** Port of `scam::rules::assess`. The Rust code is the reference; `ScamFixturesTest` keeps both equal. */
object ScamCheck {
    private val FREEMAIL = setOf(
        "gmail.com", "outlook.com", "hotmail.com", "live.com", "web.de", "gmx.de", "gmx.net", "gmx.com", "gmx.at", "yahoo.com",
        "icloud.com", "me.com", "proton.me", "protonmail.com", "t-online.de", "aol.com", "freenet.de", "posteo.de", "mailbox.org",
    )

    private class Found(val reason: ScamReason, val strong: Boolean)

    /** [ScamContext.allowed] holds the sender addresses (lower case) the user trusts. */
    fun check(mail: ScamMail, context: ScamContext): ScamResult {
        val allowed = mail.fromAddress.trim().lowercase() in context.allowed
        return assess(mail, context, allowed)
    }

    internal fun assess(mail: ScamMail, context: ScamContext, allowed: Boolean): ScamResult {
        val signals = HeaderSignals.parse(mail.headers)
        val domain = domainOf(mail.fromAddress) ?: return ScamResult(ScamLevel.NONE, emptyList())
        val reg = registrableDomain(domain)
        val isOwn = domain in context.ownDomains || reg in context.ownDomains
        val isKnown = isOwn || domain in context.knownDomains || reg in context.knownDomains
        val bulk = signals.isBulk
        val brandKnown = isKnown && reg !in FREEMAIL
        val found = ArrayList<Found>()

        addressInText(mail.fromName)?.let { addr ->
            domainOf(addr)?.let { addrDomain ->
                if (registrableDomain(addrDomain) != reg) {
                    found += Found(ScamReason("name_has_other_address", mapOf("address" to addr, "domain" to domain)), true)
                }
            }
        }

        signals.auth?.let { auth ->
            val failed = when {
                auth.dmarc == Verdict.FAIL -> "dmarc"
                auth.spf == Verdict.FAIL && auth.dkim != Verdict.PASS && auth.dmarc != Verdict.PASS -> "spf"
                isOwn && !auth.anyPass() -> "none_passed"
                else -> null
            }
            if (failed != null) found += Found(ScamReason("auth_fail", mapOf("domain" to domain, "failed" to failed)), isKnown)
        }

        val brandDomains = BRANDS.flatMap { it.second }
        if (!brandKnown && reg !in brandDomains) {
            val similar = ArrayList<String>()
            similar += brandDomains.filter { isLookalike(reg, it) }
            similar += context.ownDomains.filter { isLookalike(reg, it) }
            similar += context.knownDomains.filter { isConfusable(reg, it) }
            val target = similar.sorted().firstOrNull()
            if (target != null) {
                found += Found(ScamReason("lookalike_domain", mapOf("domain" to domain, "similar_to" to target)), true)
            }
        }

        if (!isKnown && domain.split('.').any { it.startsWith("xn--") }) {
            found += Found(ScamReason("punycode_domain", mapOf("domain" to domain)), false)
        }

        if (!brandKnown) {
            brandInName(mail.fromName)?.let { (brand, domains) ->
                if (reg !in domains) {
                    found += Found(ScamReason("name_brand_mismatch", mapOf("brand" to brand, "domain" to domain)), false)
                }
            }
        }

        if (!bulk) {
            val other = mail.replyTo.firstNotNullOfOrNull { r ->
                val addr = addressInText(r) ?: r.trim()
                val d = domainOf(addr) ?: return@firstNotNullOfOrNull null
                d.takeIf { registrableDomain(it) != reg }
            }
            if (other != null) found += Found(ScamReason("reply_to_differs", mapOf("domain" to other)), false)
        }

        val hasAuthFail = found.any { it.reason.code == "auth_fail" }
        if (!bulk && !hasAuthFail && isKnown && !isOwn) {
            val unseen = mail.fromAddress.trim().lowercase() !in context.knownAddresses
            if (unseen && signals.auth?.anyPass() == false) {
                found += Found(ScamReason("new_address_on_known_domain", mapOf("domain" to domain)), false)
            }
        }

        if (allowed) found.retainAll { it.reason.code == "auth_fail" && isOwn }

        val level = when {
            found.isEmpty() -> ScamLevel.NONE
            found.any { it.strong } || (found.size > 1 && found.any { it.reason.code == "name_brand_mismatch" }) -> ScamLevel.WARNING
            else -> ScamLevel.CAUTION
        }
        return ScamResult(level, found.map { it.reason })
    }

    /** `fold` from `categorize/heuristics.rs`. */
    internal fun fold(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text.lowercase()) {
            when {
                c == 'ä' -> out.append("ae")
                c == 'ö' -> out.append("oe")
                c == 'ü' -> out.append("ue")
                c == 'ß' -> out.append("ss")
                Character.isLetterOrDigit(c) -> out.append(c)
                else -> out.append(' ')
            }
        }
        return out.toString()
    }

    private fun brandInName(name: String): Pair<String, List<String>>? {
        val padded = " " + fold(name).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") + " "
        return BRANDS.firstOrNull { (brand, _) ->
            padded.contains(" " + fold(brand).trim() + " ") &&
                (brand != "ing" || name.split(Regex("[^\\p{L}\\p{N}]")).any { it == "ING" })
        }
    }
}
