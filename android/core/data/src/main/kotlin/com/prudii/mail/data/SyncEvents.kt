package com.prudii.mail.data

/** Takes notable events for the sync log. [record] accepts fixed words only, never user data. */
fun interface SyncEvents {
    fun record(kind: AccountKind, event: String)
}
