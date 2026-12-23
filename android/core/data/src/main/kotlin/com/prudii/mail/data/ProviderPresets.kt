package com.prudii.mail.data

/** How the user proves who they are at the provider. */
enum class SignInWay { GOOGLE, MICROSOFT, PASSWORD }

data class ServerPreset(val host: String, val port: Int, val security: MailSecurity)

data class ProviderPreset(
    val id: String,
    val name: String,
    val color: Int,
    val signIn: SignInWay,
    val imap: ServerPreset,
    val smtp: ServerPreset,
    val pop3: ServerPreset?,
    /** The provider takes no normal password (Apple, Fastmail, Google). */
    val appPasswordOnly: Boolean,
    val appPasswordUrl: String?,
    val pop3AppPasswordUrl: String?,
    val pop3EnableUrl: String?,
)

/** The providers of the desktop list (`src/lib/providers.ts`) without ProtonMail and the manual entry. */
object ProviderPresets {
    private fun tls(host: String, port: Int = 993) = ServerPreset(host, port, MailSecurity.TLS)
    private fun starttls(host: String) = ServerPreset(host, 587, MailSecurity.STARTTLS)

    /** In the order of the screen: google, microsoft, apple, gmx, webde, fastmail. */
    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            "google", "Google", 0xFFEA4335.toInt(), SignInWay.GOOGLE,
            tls("imap.gmail.com"), starttls("smtp.gmail.com"), tls("pop.gmail.com", 995), true,
            "https://myaccount.google.com/apppasswords", null, "https://support.google.com/mail/answer/7104828",
        ),
        ProviderPreset(
            "microsoft", "Microsoft", 0xFF0078D4.toInt(), SignInWay.MICROSOFT,
            tls("outlook.office365.com"), starttls("smtp.office365.com"), null, false,
            "https://account.live.com/proofs/AppPassword", null, null,
        ),
        ProviderPreset(
            "apple", "Apple", 0xFF555555.toInt(), SignInWay.PASSWORD,
            tls("imap.mail.me.com"), starttls("smtp.mail.me.com"), null, true,
            "https://appleid.apple.com/account/manage", null, null,
        ),
        ProviderPreset(
            "gmx", "GMX", 0xFF1C449B.toInt(), SignInWay.PASSWORD,
            tls("imap.gmx.net"), starttls("mail.gmx.net"), tls("pop.gmx.net", 995), false,
            "https://gmx.net/email/sicherheit/", null, "https://hilfe.gmx.net/pop-imap/einschalten.html",
        ),
        ProviderPreset(
            "webde", "WEB.DE", 0xFFFFD800.toInt(), SignInWay.PASSWORD,
            tls("imap.web.de"), starttls("smtp.web.de"), tls("pop3.web.de", 995), false,
            "https://web.de/email/sicherheit/", null, "https://hilfe.web.de/pop-imap/einschalten.html",
        ),
        ProviderPreset(
            "fastmail", "Fastmail", 0xFF69639F.toInt(), SignInWay.PASSWORD,
            tls("imap.fastmail.com"), starttls("smtp.fastmail.com"), tls("pop.fastmail.com", 995), true,
            null, "https://www.fastmail.help/hc/en-us/articles/360058752854", null,
        ),
    )

    fun byId(id: String): ProviderPreset? = all.find { it.id == id }

    /** The provider whose IMAP or POP3 host this is; the case of the host does not matter. */
    fun byHost(host: String): ProviderPreset? =
        all.find { it.imap.host.equals(host, true) || it.pop3?.host.equals(host, true) }
}
