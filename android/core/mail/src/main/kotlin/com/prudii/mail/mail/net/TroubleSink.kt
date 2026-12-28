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
    /**
     * The first step that went wrong in this run, as a short word for the fetch log (see [cleanCause]). Only the
     * first is kept: the ones after it are mostly its consequences.
     */
    @Volatile
    var cause: String? = null
        private set

    internal fun cause(word: String) {
        if (cause == null) cause = cleanCause(word)
    }

    companion object Key : CoroutineContext.Key<TroubleSink>
}

/** Tells the [TroubleSink] of the calling coroutine, if there is one. */
suspend fun reportTrouble(trouble: ConnectionTrouble) {
    coroutineContext[TroubleSink]?.last = trouble
}

/**
 * Tells the [TroubleSink] of the calling coroutine, if there is one, which step failed and how. [word] holds only
 * fixed names, status numbers and error codes: never an address, a link, a token or a server text.
 */
suspend fun reportCause(word: String) {
    coroutineContext[TroubleSink]?.cause(word)
}

private const val CAUSE_LENGTH = 48

/** A cause that is safe to write into a file that is shared: a-z, 0-9 and . _ - only, at most 48 characters. */
fun cleanCause(word: String): String = word.lowercase().map { if (it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_') it else '-' }
    .joinToString("").take(CAUSE_LENGTH)
