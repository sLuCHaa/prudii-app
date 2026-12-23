package com.prudii.mail.rules

/** Port of `src-tauri/src/scam/auth.rs`. */
internal enum class Verdict(val rank: Int) {
    PASS(3), FAIL(2), SOFTFAIL(1), OTHER(0);

    companion object {
        fun fromToken(token: String) = when (token) {
            "pass" -> PASS
            "fail" -> FAIL
            "softfail" -> SOFTFAIL
            else -> OTHER
        }
    }
}

internal data class AuthResults(val spf: Verdict? = null, val dkim: Verdict? = null, val dmarc: Verdict? = null) {
    fun anyPass(): Boolean = listOf(spf, dkim, dmarc).contains(Verdict.PASS)

    companion object {
        private fun stripComments(header: String): String {
            var depth = 0
            val out = StringBuilder(header.length)
            for (c in header) {
                when {
                    c == '(' -> depth++
                    c == ')' -> depth = maxOf(0, depth - 1)
                    depth == 0 -> out.append(c)
                }
            }
            return out.toString()
        }

        private fun merge(current: Verdict?, next: Verdict): Verdict =
            if (current != null && current.rank >= next.rank) current else next

        fun parse(header: String): AuthResults? {
            val cleaned = stripComments(header).map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")
            var out = AuthResults()
            for (token in cleaned.split(Regex("[\\s;]"))) {
                val eq = token.indexOf('=')
                if (eq < 0) continue
                val name = token.substring(0, eq)
                val verdict = Verdict.fromToken(token.substring(eq + 1))
                out = when (name) {
                    "spf" -> out.copy(spf = merge(out.spf, verdict))
                    "dkim" -> out.copy(dkim = merge(out.dkim, verdict))
                    "dmarc" -> out.copy(dmarc = merge(out.dmarc, verdict))
                    else -> out
                }
            }
            return out.takeIf { it != AuthResults() }
        }
    }
}
