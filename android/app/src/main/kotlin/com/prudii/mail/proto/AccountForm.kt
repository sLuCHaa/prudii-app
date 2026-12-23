package com.prudii.mail.proto

import com.prudii.mail.*
import com.prudii.mail.account.*
import androidx.compose.runtime.saveable.Saver
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3Security
import java.net.IDN

enum class FormField { HOST, PORT, USER, DAYS }

/** What the user typed. Survives a rotation, so the password must never be in here. */
data class AccountForm(
    val id: String,
    val kind: AccountKind = AccountKind.IMAP,
    val host: String = "",
    val port: String = "993",
    val security: Pop3Security = Pop3Security.TLS,
    val user: String = "",
    /** What a POP3 fetch does with the mail on the server. Starts as the stored rule: every save replaces the whole server. */
    val pop3Rule: Pop3Rule = Pop3Rule(),
    /** What is typed in the days field; [pop3Rule] keeps the last valid number. */
    val daysText: String = pop3Rule.days.toString(),
    /** Tells a password lost in a rotation from one never typed. */
    val passwordTyped: Boolean = false,
    /** Errors only show after the first try to save. */
    val submitted: Boolean = false,
) {
    constructor(account: MailAccount) : this(
        id = account.id,
        kind = account.server.kind,
        host = account.server.host,
        port = account.server.port.toString(),
        security = account.server.security,
        user = account.server.user,
        pop3Rule = account.server.pop3Rule,
    )

    fun withKind(kind: AccountKind) =
        withPortOf(copy(kind = kind, security = Pop3Security.TLS))

    fun withKeep(keep: Pop3Keep) = copy(pop3Rule = pop3Rule.copy(keep = keep), daysText = pop3Rule.days.toString())

    fun withLocal(withLocal: Boolean) = copy(pop3Rule = pop3Rule.copy(withLocal = withLocal))

    fun withDaysText(text: String): AccountForm {
        val days = daysOf(text) ?: return copy(daysText = text)
        return copy(daysText = text, pop3Rule = pop3Rule.copy(days = days))
    }

    fun withSecurity(security: Pop3Security) = withPortOf(copy(security = security))

    /** Follows the usual port, but keeps one the user chose. */
    private fun withPortOf(changed: AccountForm) =
        if (port == usualPort()) changed.copy(port = changed.usualPort()) else changed

    private fun usualPort() = when {
        kind != AccountKind.POP3 -> "993"
        security == Pop3Security.TLS -> "995"
        else -> "110"
    }

    fun errors(): Set<FormField> = buildSet {
        if (cleanHost() == null) add(FormField.HOST)
        if (cleanPort() == null) add(FormField.PORT)
        if (user.isBlank()) add(FormField.USER)
        if (daysWrong()) add(FormField.DAYS)
    }

    /** The days only matter while "after N days" is chosen. */
    fun daysWrong() = kind == AccountKind.POP3 && pop3Rule.keep == Pop3Keep.AFTER_DAYS && daysOf(daysText) == null

    /** Null while there are [errors]. */
    fun server(): ServerSettings? {
        if (user.isBlank()) return null
        return ServerSettings(
            kind, cleanHost() ?: return null, cleanPort() ?: return null, security, user.trim(),
            pop3Rule = if (kind == AccountKind.POP3) pop3Rule else Pop3Rule(),
        ).takeUnless { daysWrong() }
    }

    private fun cleanHost(): String? = try {
        IDN.toASCII(host.trim().removeSuffix(".")).lowercase()
            .takeIf { it.length <= 253 && HOST.matches(it) }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun daysOf(text: String) = text.trim().toIntOrNull()?.takeIf { it in 1..365 }

    private fun cleanPort() = port.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    override fun toString() = "AccountForm(redacted)"

    companion object {
        private val HOST = Regex("$LABEL(\\.$LABEL)*")

        val Saver = Saver<AccountForm?, ArrayList<String>>(
            save = { form ->
                form?.run {
                    arrayListOf(
                        id, kind.name, host, port, security.name, user,
                        passwordTyped.toString(), submitted.toString(),
                        pop3Rule.keep.name, pop3Rule.days.toString(), pop3Rule.withLocal.toString(), daysText,
                    )
                }
            },
            restore = {
                AccountForm(
                    id = it[0],
                    kind = AccountKind.valueOf(it[1]),
                    host = it[2],
                    port = it[3],
                    security = Pop3Security.valueOf(it[4]),
                    user = it[5],
                    passwordTyped = it[6].toBoolean(),
                    submitted = it[7].toBoolean(),
                    pop3Rule = Pop3Rule(Pop3Keep.valueOf(it[8]), it[9].toInt(), it[10].toBoolean()),
                    daysText = it[11],
                )
            },
        )
    }
}

private const val LABEL = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"
