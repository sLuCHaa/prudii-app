package com.prudii.mail.mail.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Takes the application context. No client key and no web client id: the account comes via setAccount. */
class PlayGoogleAuthApi(context: Context) : GoogleAuthApi {
    private val context = context.applicationContext

    override fun isAvailable() =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    override fun isTemporarilyUnavailable() =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) in TEMPORARY

    @Suppress("DEPRECATION")
    override fun chooseAccountIntent(): Intent =
        AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf(GOOGLE_TYPE),
            true,
            null,
            null,
            null,
            null,
        )

    override suspend fun authorize(email: String): GoogleGrant {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GMAIL_SCOPE)))
            .setAccount(Account(email, GOOGLE_TYPE))
            .build()
        val result = Identity.getAuthorizationClient(context).authorize(request).await()
        return grant(result)
    }

    override fun grantFrom(data: Intent?): GoogleGrant {
        try {
            return grant(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
        } catch (e: ApiException) {
            throw GoogleAuthException(e.statusCode)
        }
    }

    override suspend fun clear(token: String) {
        withContext(Dispatchers.IO) {
            try {
                GoogleAuthUtil.clearToken(context, token)
            } catch (e: Exception) {
                throw GoogleAuthException(OTHER)
            }
        }
    }

    private fun grant(result: AuthorizationResult): GoogleGrant {
        result.pendingIntent?.let { return GoogleGrant.Consent(it) }
        val token = result.accessToken ?: throw GoogleAuthException(OTHER)
        return GoogleGrant.Token(token)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener {
            cont.resumeWithException(GoogleAuthException((it as? ApiException)?.statusCode ?: OTHER))
        }
        addOnCanceledListener { cont.cancel() }
    }

    private companion object {
        const val GOOGLE_TYPE = "com.google"
        const val OTHER = -1
        val TEMPORARY = setOf(
            ConnectionResult.SERVICE_UPDATING,
            ConnectionResult.NETWORK_ERROR,
            ConnectionResult.TIMEOUT,
            ConnectionResult.INTERNAL_ERROR,
        )
    }
}
