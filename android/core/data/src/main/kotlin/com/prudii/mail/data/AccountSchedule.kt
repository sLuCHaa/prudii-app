package com.prudii.mail.data

enum class AccountKind { IMAP, GMAIL, OUTLOOK, POP3 }

enum class SyncMode { INSTANT, EVERY_5, EVERY_15, EVERY_30, EVERY_60, MANUAL }

/** IMAP IDLE support of the server; UNKNOWN is tried like YES. */
enum class IdleSupport { UNKNOWN, YES, NO }

/** What the sync planner needs to know about one account. [lastRunAt] is epoch millis. */
data class AccountSchedule(
    val id: String,
    val kind: AccountKind,
    val mode: SyncMode,
    val idle: IdleSupport,
    val lastRunAt: Long?,
    /** Not fetched over mobile data, except when the user asks. */
    val wifiOnly: Boolean = false,
)
