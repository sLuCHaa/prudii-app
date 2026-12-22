package com.prudii.mail.data

/** Takes notable events for the sync log. [record] accepts fixed words only, never user data. */
fun interface SyncEvents {
    fun record(kind: AccountKind, event: String)

    /** Like [record], for an event that ended after [durationMillis]. Implementations may ignore it. */
    fun record(kind: AccountKind, event: String, durationMillis: Long) = record(kind, event)
}
