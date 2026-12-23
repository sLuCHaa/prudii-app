package com.prudii.mail.mail.net

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Put into the coroutine context of a sync: a syncer says in it why the server could not be used, so that the
 * caller can tell the user without every syncer needing a callback of its own.
 */
class TroubleSink(@Volatile var last: ConnectionTrouble = ConnectionTrouble.SERVER) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TroubleSink>
}

/** Tells the [TroubleSink] of the calling coroutine, if there is one. */
suspend fun reportTrouble(trouble: ConnectionTrouble) {
    coroutineContext[TroubleSink]?.last = trouble
}
