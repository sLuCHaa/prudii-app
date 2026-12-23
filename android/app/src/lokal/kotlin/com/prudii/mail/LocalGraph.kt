package com.prudii.mail

import android.app.Activity
import com.prudii.mail.mail.auth.GRAPH_SCOPES
import com.prudii.mail.mail.auth.MicrosoftAuthApi
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MicrosoftTrouble

/** A Graph server and a sign-in that need no Microsoft page; only the local test variant has one. */
class LocalGraph(val baseUrl: String, val auth: MicrosoftAuthApi)

/** Sign-in without a Microsoft page: an invented test account and a fixed token for Graph. */
private class InventedMicrosoftAuth : MicrosoftAuthApi {
    override suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean): String {
        if (scopes != GRAPH_SCOPES) throw MicrosoftAuthException(MicrosoftTrouble.DECLINED, null)
        return "lokal-token"
    }

    override suspend fun signIn(
        activity: Activity,
        scopes: List<String>,
        alsoAuthorize: List<String>,
        loginHint: String?,
    ) = MicrosoftLogin("lokal-login", "testkonto@example.test")

    override suspend fun remove(loginId: String) = Unit
}

fun localGraph(): LocalGraph? =
    BuildConfig.LOKAL_GRAPH.takeIf { it.isNotEmpty() }?.let { LocalGraph(it, InventedMicrosoftAuth()) }
