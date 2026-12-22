package com.prudii.mail.mail.auth

import android.app.PendingIntent
import android.content.Intent
import java.util.concurrent.ConcurrentHashMap

const val GMAIL_SCOPE = "https://mail.google.com/"

sealed interface GoogleGrant {
    data class Token(val value: String) : GoogleGrant {
        override fun toString() = "Token(redacted)"
    }

    data class Consent(val intent: PendingIntent) : GoogleGrant
}

class GoogleAuthException(val code: Int) : Exception("google auth $code")

interface GoogleAuthApi {
    fun isAvailable(): Boolean

    /** True when [isAvailable] is false only for now, for example while the Play services update. */
    fun isTemporarilyUnavailable(): Boolean = false

    fun chooseAccountIntent(): Intent

    /** Throws [GoogleAuthException]. */
    suspend fun authorize(email: String): GoogleGrant

    fun grantFrom(data: Intent?): GoogleGrant

    suspend fun clear(token: String)
}

/** Gmail tokens from the Play services. Tokens stay in memory only. */
class GoogleAuth(private val api: GoogleAuthApi) {
    private val last = ConcurrentHashMap<String, String>()

    suspend fun token(email: String): TokenResult {
        if (!api.isAvailable()) {
            return if (api.isTemporarilyUnavailable()) TokenResult.Offline else TokenResult.NeedsLogin
        }
        return try {
            when (val grant = api.authorize(email)) {
                is GoogleGrant.Token -> {
                    last[email] = grant.value
                    TokenResult.Ok(grant.value)
                }
                is GoogleGrant.Consent -> TokenResult.NeedsLogin
            }
        } catch (e: GoogleAuthException) {
            if (e.code == SIGN_IN_REQUIRED || e.code == INVALID_ACCOUNT) TokenResult.NeedsLogin else TokenResult.Offline
        }
    }

    suspend fun refused(email: String) {
        val token = last.remove(email) ?: return
        try {
            api.clear(token)
        } catch (e: GoogleAuthException) {
            // The next token() asks again; nothing to add.
        }
    }

    private companion object {
        const val SIGN_IN_REQUIRED = 4
        const val INVALID_ACCOUNT = 5
    }
}
