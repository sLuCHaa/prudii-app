package com.prudii.mail.accounts

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.ProviderPreset
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.data.ServerPreset
import com.prudii.mail.data.SignInWay
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import java.net.IDN

enum class SetupPage { WELCOME, PROVIDER, SIGN_IN, SERVERS, POP3_RULE, BROWSER, CHECK, FETCH, NOTIFICATIONS, BATTERY, SAMSUNG }

enum class SetupField { ADDRESS, PASSWORD, USER, HOST, PORT, SMTP_HOST, SMTP_PORT, DAYS }

const val CUSTOM_PRESET = "custom"

/** What the user typed, without the password. Safe to keep in a [androidx.lifecycle.SavedStateHandle]. */
data class SetupForm(
    /** Null: nothing chosen yet. */
    val presetId: String? = null,
    val kind: AccountKind = AccountKind.IMAP,
    val address: String = "",
    val user: String = "",
    /** The user follows the address until it is changed by hand. */
    val userEdited: Boolean = false,
    val displayName: String = "",
    val color: Int? = null,
    val host: String = "",
    val port: String = "993",
    val security: MailSecurity = MailSecurity.TLS,
    val smtpHost: String = "",
    val smtpPort: String = "587",
    val smtpSecurity: MailSecurity = MailSecurity.STARTTLS,
    val pop3Rule: Pop3Rule = Pop3Rule(),
    /** What is typed in the days field; [pop3Rule] keeps the last valid number. */
    val daysText: String = pop3Rule.days.toString(),
    val appPassword: Boolean = false,
) {
    val preset: ProviderPreset? get() = presetId?.let(ProviderPresets::byId)

    val manual: Boolean get() = presetId == CUSTOM_PRESET

    /** The way in is the browser, not a password. */
    val browser: Boolean
        get() = preset?.let { it.signIn != SignInWay.PASSWORD && !appPassword } == true

    /** IMAP or POP3 is the user's choice. */
    val canChooseKind: Boolean
        get() = manual || preset?.let { it.signIn == SignInWay.PASSWORD && it.pop3 != null } == true

    /** Spaces and line breaks never belong to such a password. */
    fun cleanPassword(raw: String): String {
        val text = raw.trimEnd('\r', '\n')
        return if (preset?.appPasswordOnly == true) text.filterNot { it.isWhitespace() } else text
    }

    fun path(welcome: Boolean): List<SetupPage> = buildList {
        if (welcome) add(SetupPage.WELCOME)
        add(SetupPage.PROVIDER)
        if (presetId == null) return@buildList
        if (browser) {
            add(SetupPage.BROWSER)
        } else {
            add(SetupPage.SIGN_IN)
            if (manual) add(SetupPage.SERVERS)
            if (kind == AccountKind.POP3) add(SetupPage.POP3_RULE)
        }
        add(SetupPage.CHECK)
        add(SetupPage.FETCH)
    }

    fun withPreset(id: String): SetupForm {
        val preset = ProviderPresets.byId(id)
        val base = copy(presetId = id, pop3Rule = Pop3Rule(), daysText = Pop3Rule().days.toString(), appPassword = false)
        if (preset == null) {
            return base.copy(
                kind = AccountKind.IMAP, host = "", port = "993", security = MailSecurity.TLS,
                smtpHost = "", smtpPort = "587", smtpSecurity = MailSecurity.STARTTLS,
            )
        }
        val kind = when (preset.signIn) {
            SignInWay.GOOGLE -> AccountKind.GMAIL
            SignInWay.MICROSOFT -> AccountKind.OUTLOOK
            SignInWay.PASSWORD -> AccountKind.IMAP
        }
        return base.copy(kind = kind).withServer(preset.imap).copy(
            smtpHost = preset.smtp.host,
            smtpPort = preset.smtp.port.toString(),
            smtpSecurity = preset.smtp.security,
        )
    }

    private fun withServer(server: ServerPreset) =
        copy(host = server.host, port = server.port.toString(), security = server.security)

    fun withKind(kind: AccountKind): SetupForm {
        val preset = preset
        return when {
            preset != null -> {
                val server = (if (kind == AccountKind.POP3) preset.pop3 else null) ?: preset.imap
                copy(kind = kind).withServer(server)
            }
            else -> usualPortFollows(copy(kind = kind, security = MailSecurity.TLS))
        }
    }

    fun withSecurity(security: MailSecurity) = usualPortFollows(copy(security = security))

    /** Follows the usual port, but keeps one the user chose. */
    private fun usualPortFollows(changed: SetupForm) =
        if (port.trim() == usualPort()) changed.copy(port = changed.usualPort()) else changed

    private fun usualPort() = when {
        kind != AccountKind.POP3 -> if (security == MailSecurity.TLS) "993" else "143"
        security == MailSecurity.TLS -> "995"
        else -> "110"
    }

    fun withSmtpSecurity(security: MailSecurity): SetupForm {
        val follows = smtpPort.trim() == usualSmtpPort(smtpSecurity)
        return copy(smtpSecurity = security, smtpPort = if (follows) usualSmtpPort(security) else smtpPort)
    }

    private fun usualSmtpPort(security: MailSecurity) = if (security == MailSecurity.TLS) "465" else "587"

    fun withAddress(text: String) = copy(address = text, user = if (userEdited) user else text.trim())

    fun withUser(text: String) = copy(user = text, userEdited = true)

    fun withKeep(keep: Pop3Keep) = copy(pop3Rule = pop3Rule.copy(keep = keep))

    fun withWithLocal(value: Boolean) = copy(pop3Rule = pop3Rule.copy(withLocal = value))

    fun withDaysText(text: String): SetupForm {
        val days = daysOf(text) ?: return copy(daysText = text)
        return copy(daysText = text, pop3Rule = pop3Rule.copy(days = days))
    }

    /** What is wrong, for the ways with a password; the browser needs no data. */
    fun errors(): Set<SetupField> = buildSet {
        if (browser) {
            if (address.isNotBlank() && !validAddress(address)) add(SetupField.ADDRESS)
            return@buildSet
        }
        if (!validAddress(address)) add(SetupField.ADDRESS)
        if (user.isBlank()) add(SetupField.USER)
        if (cleanHost(host) == null) add(SetupField.HOST)
        if (cleanPort(port) == null) add(SetupField.PORT)
        if (smtpHost.isNotBlank()) {
            if (cleanHost(smtpHost) == null) add(SetupField.SMTP_HOST)
            if (cleanPort(smtpPort) == null) add(SetupField.SMTP_PORT)
        }
        if (kind == AccountKind.POP3 && pop3Rule.keep == Pop3Keep.AFTER_DAYS && daysOf(daysText) == null) {
            add(SetupField.DAYS)
        }
    }

    /** Null while there are [errors]. [id] is made once per setup. */
    fun draft(id: String, fallbackColor: Int?): AccountDraft? {
        if (errors().isNotEmpty()) return null
        val incoming = ServerDraft(cleanHost(host) ?: return null, cleanPort(port) ?: return null, security)
        val smtp = if (kind == AccountKind.OUTLOOK || smtpHost.isBlank()) {
            null
        } else {
            ServerDraft(cleanHost(smtpHost) ?: return null, cleanPort(smtpPort) ?: return null, smtpSecurity)
        }
        return AccountDraft(
            id = id,
            presetId = presetId ?: CUSTOM_PRESET,
            kind = kind,
            address = address.trim(),
            user = user.trim(),
            displayName = displayName.trim(),
            color = color ?: fallbackColor,
            incoming = incoming,
            smtp = smtp,
            pop3Rule = if (kind == AccountKind.POP3) pop3Rule else Pop3Rule(),
            appPassword = kind == AccountKind.GMAIL && appPassword,
        )
    }

    fun toSaved(): ArrayList<String> = arrayListOf(
        presetId.orEmpty(), kind.name, address, user, userEdited.toString(), displayName, color?.toString().orEmpty(),
        host, port, security.name, smtpHost, smtpPort, smtpSecurity.name,
        pop3Rule.keep.name, pop3Rule.days.toString(), pop3Rule.withLocal.toString(), daysText, appPassword.toString(),
    )

    override fun toString() = "SetupForm(redacted)"

    companion object {
        private val HOST = Regex("$LABEL(\\.$LABEL)*")

        fun fromSaved(list: List<String>) = SetupForm(
            presetId = list[0].ifEmpty { null },
            kind = AccountKind.valueOf(list[1]),
            address = list[2],
            user = list[3],
            userEdited = list[4].toBoolean(),
            displayName = list[5],
            color = list[6].toIntOrNull(),
            host = list[7],
            port = list[8],
            security = MailSecurity.valueOf(list[9]),
            smtpHost = list[10],
            smtpPort = list[11],
            smtpSecurity = MailSecurity.valueOf(list[12]),
            pop3Rule = Pop3Rule(Pop3Keep.valueOf(list[13]), list[14].toInt(), list[15].toBoolean()),
            daysText = list[16],
            appPassword = list[17].toBoolean(),
        )

        fun cleanHost(text: String): String? = try {
            IDN.toASCII(text.trim().removeSuffix(".")).lowercase().takeIf { it.length <= 253 && HOST.matches(it) }
        } catch (_: IllegalArgumentException) {
            null
        }

        internal fun cleanPort(text: String) = text.trim().toIntOrNull()?.takeIf { it in 1..65535 }

        private fun daysOf(text: String) = text.trim().toIntOrNull()?.takeIf { it in 1..365 }

        private fun validAddress(text: String): Boolean {
            val trimmed = text.trim()
            val at = trimmed.lastIndexOf('@')
            if (at < 1) return false
            val local = trimmed.substring(0, at)
            return local.none { it.isWhitespace() || it == '@' } && cleanHost(trimmed.substring(at + 1)) != null
        }
    }
}

private const val LABEL = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"
