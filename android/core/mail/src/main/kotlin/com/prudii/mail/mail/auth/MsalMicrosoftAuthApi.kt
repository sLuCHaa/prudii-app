package com.prudii.mail.mail.auth

import android.app.Activity
import android.content.Context
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.IMultipleAccountPublicClientApplication
import com.microsoft.identity.client.IPublicClientApplication
import com.microsoft.identity.client.Prompt
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SilentAuthenticationCallback
import com.microsoft.identity.client.exception.MsalClientException
import com.microsoft.identity.client.exception.MsalDeclinedScopeException
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalServiceException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import com.microsoft.identity.client.exception.MsalUserCancelException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** MSAL behind [MicrosoftAuthApi]. Uses only the callback variants: blocking ones would ignore timeouts. */
class MsalMicrosoftAuthApi(context: Context, private val configResource: Int) : MicrosoftAuthApi {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private var client: IMultipleAccountPublicClientApplication? = null

    /** Created on first use, not at app start. */
    private suspend fun client(): IMultipleAccountPublicClientApplication = lock.withLock {
        client ?: create().also { client = it }
    }

    private suspend fun create(): IMultipleAccountPublicClientApplication =
        suspendCancellableCoroutine { cont ->
            try {
                PublicClientApplication.createMultipleAccountPublicClientApplication(
                    appContext,
                    configResource,
                    object : IPublicClientApplication.IMultipleAccountApplicationCreatedListener {
                        override fun onCreated(application: IMultipleAccountPublicClientApplication) {
                            cont.resume(application)
                        }

                        override fun onError(exception: MsalException) {
                            cont.resumeWithException(exception.toTrouble())
                        }
                    },
                )
            } catch (e: Exception) {
                cont.resumeWithException(MicrosoftAuthException(MicrosoftTrouble.TEMPORARY, e.javaClass.simpleName))
            }
        }

    private suspend fun account(loginId: String): IAccount {
        val app = client()
        return suspendCancellableCoroutine { cont ->
            app.getAccount(
                loginId,
                object : IMultipleAccountPublicClientApplication.GetAccountCallback {
                    override fun onTaskCompleted(result: IAccount?) {
                        if (result == null) {
                            cont.resumeWithException(MicrosoftAuthException(MicrosoftTrouble.NEEDS_LOGIN, null))
                        } else {
                            cont.resume(result)
                        }
                    }

                    override fun onError(exception: MsalException) {
                        cont.resumeWithException(exception.toTrouble())
                    }
                },
            )
        }
    }

    override suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean): String {
        val app = client()
        val account = account(loginId)
        return suspendCancellableCoroutine { cont ->
            val parameters = AcquireTokenSilentParameters.Builder()
                .forAccount(account)
                .fromAuthority(account.authority)
                .withScopes(scopes)
                .forceRefresh(forceRefresh)
                .withCallback(object : SilentAuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) {
                        cont.resume(result.accessToken)
                    }

                    override fun onError(exception: MsalException) {
                        cont.resumeWithException(exception.toTrouble())
                    }
                })
                .build()
            app.acquireTokenSilentAsync(parameters)
        }
    }

    override suspend fun signIn(
        activity: Activity,
        scopes: List<String>,
        alsoAuthorize: List<String>,
        loginHint: String?,
    ): MicrosoftLogin {
        val app = client()
        return suspendCancellableCoroutine { cont ->
            val builder = AcquireTokenParameters.Builder()
                .startAuthorizationFromActivity(activity)
                .withScopes(scopes)
                .withCallback(object : AuthenticationCallback {
                    override fun onCancel() {
                        cont.resumeWithException(MicrosoftAuthException(MicrosoftTrouble.CANCELLED, null))
                    }

                    override fun onSuccess(result: IAuthenticationResult) {
                        cont.resume(MicrosoftLogin(result.account.id, result.account.username))
                    }

                    override fun onError(exception: MsalException) {
                        cont.resumeWithException(exception.toTrouble())
                    }
                })
            if (alsoAuthorize.isNotEmpty()) builder.withOtherScopesToAuthorize(alsoAuthorize)
            // Without a hint the browser would silently take the account already signed in.
            if (loginHint == null) builder.withPrompt(Prompt.SELECT_ACCOUNT) else builder.withLoginHint(loginHint)
            app.acquireToken(builder.build())
        }
    }

    override suspend fun remove(loginId: String) {
        val app = client()
        val account = try {
            account(loginId)
        } catch (e: MicrosoftAuthException) {
            if (e.trouble == MicrosoftTrouble.NEEDS_LOGIN) return else throw e
        }
        suspendCancellableCoroutine { cont ->
            app.removeAccount(
                account,
                object : IMultipleAccountPublicClientApplication.RemoveAccountCallback {
                    override fun onRemoved() {
                        cont.resume(Unit)
                    }

                    override fun onError(exception: MsalException) {
                        cont.resumeWithException(exception.toTrouble())
                    }
                },
            )
        }
    }
}

private val ADMIN_CONSENT_CODES = Regex("AADSTS(90094|90095|65001)(?!\\d)")
private val OFFLINE_CODES = setOf("device_network_not_available", "io_error")

internal fun MsalException.toTrouble(): MicrosoftAuthException {
    // Only the number leaves this function, never the text around it.
    val consent = ADMIN_CONSENT_CODES.find(message.orEmpty())
    if (consent != null) return MicrosoftAuthException(MicrosoftTrouble.ADMIN_CONSENT, "AADSTS" + consent.groupValues[1])
    val trouble = when (this) {
        is MsalUiRequiredException -> MicrosoftTrouble.NEEDS_LOGIN
        is MsalDeclinedScopeException -> MicrosoftTrouble.DECLINED
        is MsalUserCancelException -> MicrosoftTrouble.CANCELLED
        is MsalServiceException ->
            if (httpStatusCode >= 500 || httpStatusCode == 429) MicrosoftTrouble.TEMPORARY else MicrosoftTrouble.REFUSED
        is MsalClientException -> if (errorCode in OFFLINE_CODES) MicrosoftTrouble.OFFLINE else MicrosoftTrouble.TEMPORARY
        else -> MicrosoftTrouble.REFUSED
    }
    return MicrosoftAuthException(trouble, errorCode)
}
