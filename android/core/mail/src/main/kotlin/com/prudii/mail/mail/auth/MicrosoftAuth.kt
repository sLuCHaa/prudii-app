package com.prudii.mail.mail.auth

import android.app.Activity
import com.prudii.mail.mail.net.reportCause
import java.util.concurrent.ConcurrentHashMap

val GRAPH_SCOPES = listOf("https://graph.microsoft.com/Mail.ReadWrite", "https://graph.microsoft.com/Mail.Send")
val OUTLOOK_IMAP_SCOPES = listOf("https://outlook.office.com/IMAP.AccessAsUser.All")

enum class MicrosoftTrouble { NEEDS_LOGIN, DECLINED, CANCELLED, TEMPORARY, REFUSED, ADMIN_CONSENT, OFFLINE }

class MicrosoftAuthException(val trouble: MicrosoftTrouble, val code: String?) :
    Exception("microsoft auth $trouble")

data class MicrosoftLogin(val loginId: String, val user: String) {
    override fun toString() = "MicrosoftLogin(redacted)"
}

interface MicrosoftAuthApi {
    /** All throw [MicrosoftAuthException]. */
    suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean): String

    suspend fun signIn(
        activity: Activity,
        scopes: List<String>,
        alsoAuthorize: List<String>,
        loginHint: String?,
    ): MicrosoftLogin

    suspend fun remove(loginId: String)
}

private val RETRY_GRAPH_ONLY = setOf(MicrosoftTrouble.DECLINED, MicrosoftTrouble.REFUSED, MicrosoftTrouble.ADMIN_CONSENT)

/** Graph and Outlook IMAP tokens from MSAL. A token is valid for one resource, so each use asks alone. */
class MicrosoftAuth(private val api: MicrosoftAuthApi) {
    private val mustRefresh = ConcurrentHashMap.newKeySet<Pair<String, TokenUse>>()

    suspend fun token(loginId: String, use: TokenUse): TokenResult {
        val scopes = when (use) {
            TokenUse.GRAPH -> GRAPH_SCOPES
            TokenUse.OUTLOOK_IMAP -> OUTLOOK_IMAP_SCOPES
            TokenUse.GMAIL_IMAP -> return TokenResult.NeedsLogin
        }
        val key = loginId to use
        return try {
            val token = api.silent(loginId, scopes, forceRefresh = key in mustRefresh)
            mustRefresh.remove(key)
            TokenResult.Ok(token)
        } catch (e: MicrosoftAuthException) {
            // The fetch log names what MSAL said; without it "offline" could be anything from no network to a refused refresh.
            reportCause("ms-" + e.trouble.name + (e.code?.let { "-$it" } ?: ""))
            when (e.trouble) {
                MicrosoftTrouble.NEEDS_LOGIN, MicrosoftTrouble.DECLINED, MicrosoftTrouble.ADMIN_CONSENT -> TokenResult.NeedsLogin
                else -> TokenResult.Offline
            }
        }
    }

    fun refused(loginId: String, use: TokenUse) {
        mustRefresh += loginId to use
    }

    /** Graph with IMAP; if that is refused or declined, once more with Graph alone. */
    suspend fun signIn(activity: Activity, loginHint: String?): MicrosoftLogin = try {
        api.signIn(activity, GRAPH_SCOPES, OUTLOOK_IMAP_SCOPES, loginHint)
    } catch (e: MicrosoftAuthException) {
        if (e.trouble !in RETRY_GRAPH_ONLY) throw e
        api.signIn(activity, GRAPH_SCOPES, emptyList(), loginHint)
    }

    suspend fun askForImap(activity: Activity, loginHint: String): MicrosoftLogin =
        api.signIn(activity, OUTLOOK_IMAP_SCOPES, emptyList(), loginHint)

    suspend fun remove(loginId: String) {
        api.remove(loginId)
    }
}
