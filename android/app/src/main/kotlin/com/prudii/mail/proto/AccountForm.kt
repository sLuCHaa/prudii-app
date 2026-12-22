package com.prudii.mail.proto

import androidx.compose.runtime.saveable.Saver
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.pop3.Pop3Security
import java.net.IDN

enum class FormField { HOST, PORT, USER }

/** What the user typed. Survives a rotation, so the password must never be in here. */
data class AccountForm(
    val id: String,
    val kind: AccountKind = AccountKind.IMAP,
    val host: String = "",
    val port: String = "993",
    val security: Pop3Security = Pop3Security.TLS,
    val user: String = "",
    /** Tells a password lost in a rotation from one never typed. */
    val passwordTyped: Boolean = false,
    /** Errors only show after the first try to save. */
    val submitted: Boolean = false,
) {
    constructor(account: ProtoAccount) : this(
        id = account.id,
        kind = account.server.kind,
        host = account.server.host,
        port = account.server.port.toString(),
        security = account.server.security,
        user = account.server.user,
    )

    fun withKind(kind: AccountKind) =
        withPortOf(copy(kind = kind, security = Pop3Security.TLS))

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
    }

    /** Null while there are [errors]. */
    fun server(): ServerSettings? {
        if (user.isBlank()) return null
        return ServerSettings(
            kind, cleanHost() ?: return null, cleanPort() ?: return null, security, user.trim(),
        )
    }

    private fun cleanHost(): String? = try {
        IDN.toASCII(host.trim().removeSuffix(".")).lowercase()
            .takeIf { it.length <= 253 && HOST.matches(it) }
    } catch (_: IllegalArgumentException) {
        null
    }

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
                )
            },
        )
    }
}

private const val LABEL = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"
