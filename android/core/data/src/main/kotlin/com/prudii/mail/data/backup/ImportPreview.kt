package com.prudii.mail.data.backup

import com.prudii.mail.data.AccountKind

/** What the backup holds and what would be taken over. Carries no secret. */
data class ImportPreview(
    val createdAt: String,
    val accounts: List<ImportAccount>,
    val signaturesFound: Boolean,
    /** `credentials.enc` is in the backup. */
    val hasCredentials: Boolean,
    /** In the backup, but not taken over. */
    val skipped: Set<Skipped>,
)

data class ImportAccount(
    val id: String,
    val address: String,
    val displayName: String,
    val kind: AccountKind,
    /** Google or Microsoft (no token comes from the PC), or no password for it in the backup. */
    val needsSignIn: Boolean,
    /** Number of `.eml` sources that belong to this account. */
    val pop3Mails: Int,
    /** This address on this server is already on the phone (or twice in the backup): left alone. */
    val alreadyHere: Boolean,
    val notes: Set<Note>,
    /** Incoming server as the backup names it; null for Google and Microsoft (the app uses the provider's own). */
    val incoming: ServerLine? = null,
    /** Outgoing server; null if the backup has none the phone could use (or for Google and Microsoft). */
    val outgoing: ServerLine? = null,
)

/** One server the user sees before taking an account over: [protocol] is IMAP, POP3 or SMTP. */
data class ServerLine(val protocol: String, val host: String, val port: Int)

enum class Skipped { MAILS, DRAFTS, RULES, TASKS, CALENDAR, SETTINGS, ATTACHMENTS }

enum class Note {
    /** The phone starts with "delete on server: off", whatever the backup said. */
    POP3_DELETE_OFF,
}

/** Which accounts of the preview (by backup ID) are taken over, and whether their POP3 mail comes along. */
data class ImportSelection(val accountIds: Set<String>, val withPop3Mails: Boolean)

/**
 * [imported] and [needSignIn] hold the new account IDs on the phone ([needSignIn] is a part of [imported]), [failed] the
 * backup IDs that were not taken over. [pop3Mails] counts what was stored, [skipped] the mails that were left out
 * (too big, or unreadable).
 */
data class ImportResult(
    val imported: List<String>,
    val needSignIn: List<String>,
    val failed: List<String>,
    val pop3Mails: Int,
    val skipped: Int = 0,
)

/**
 * "Signatures only": which accounts on the phone would get a signature from the backup ([targets], matched by address),
 * and which addresses of the backup have a signature but no account here ([unmatched]).
 */
data class SignaturePlan(val targets: List<SignatureTarget>, val unmatched: List<String>)

/** [replaces]: the account has a signature already; it is replaced only if the user confirms. */
data class SignatureTarget(val accountId: String, val title: String, val address: String, val replaces: Boolean)

/** How far `apply` is: [done] of [total] accounts and POP3 mails. */
data class ImportProgress(val done: Int, val total: Int)
