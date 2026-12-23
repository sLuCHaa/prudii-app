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
)

enum class Skipped { MAILS, DRAFTS, RULES, TASKS, CALENDAR, SETTINGS, ATTACHMENTS }

enum class Note {
    /** The phone starts with "delete on server: off", whatever the backup said. */
    POP3_DELETE_OFF,
}
